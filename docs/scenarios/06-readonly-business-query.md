# 场景 06：实时业务只读查询与跨接口组合查询 Agent

本指南严格依据 `agent-platform-core`、`agent-platform-identity` 和真实业务样例 `samples/mds-assistant` 中的源码，说明如何以「**模型结构化规划 + 服务端白名单目录校验 + 当前用户下游会话凭据实时查询**」的方式接入只读业务查询。

## 1. Maven 依赖

~~~xml
<dependency>
  <groupId>org.dw</groupId>
  <artifactId>quick-start-boot-core</artifactId>
  <version>0.2.0-SNAPSHOT</version>
</dependency>
<dependency>
  <groupId>org.dw</groupId>
  <artifactId>quick-start-boot-identity</artifactId>
  <version>0.2.0-SNAPSHOT</version>
</dependency>
<dependency>
  <groupId>org.dw</groupId>
  <artifactId>quick-start-boot-spring-ai</artifactId>
  <version>0.2.0-SNAPSHOT</version>
</dependency>
<dependency>
  <groupId>org.dw</groupId>
  <artifactId>quick-start-boot-web</artifactId>
  <version>0.2.0-SNAPSHOT</version>
</dependency>
~~~

## 2. 端到端接线（仓库真实实现）

### 步骤 1：解析 OIDC 身份并管理下游会话租约（见 [MdsSessions.java](../../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsSessions.java#L46-L58)）

框架提供 `OidcAgentIdentityResolver` 和 `OidcBusinessSessions<T>`，业务实现 `BusinessSessionIssuer<T>` 对接下游会话换取与撤销：

~~~java
import java.net.URI;
import java.util.UUID;
import quick.start.boot.agentplatform.identity.AgentIdentity;
import quick.start.boot.agentplatform.identity.oidc.OidcAgentIdentityResolver;
import quick.start.boot.agentplatform.identity.session.BusinessSessionIssuer;
import quick.start.boot.agentplatform.identity.session.OidcBusinessSessions;

// MdsSessions 构造函数中的真实接线：
this.identities = new OidcAgentIdentityResolver(URI.create(issuer), "userId");
this.sessions = new OidcBusinessSessions<>("mds", identities, new BusinessSessionIssuer<>() {
    @Override
    public Lease create(AgentIdentity identity) {
        return new Lease(username(identity), UUID.randomUUID());
    }

    @Override
    public void revoke(AgentIdentity identity, Lease lease) {
        MdsSessions.this.exchange(lease, "revoke", Void.class);
    }
});
~~~

### 步骤 2：声明跨接口固定组合计划（见 [MdsQueries.java](../../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsQueries.java#L210-L238)）

跨接口组合查询使用 `BusinessQueryPlanExecutor<C>` 在服务端固定步骤、依赖与结果组装器（以下为 `MdsQueries.flowStepOverviewPlan()` 与 `assembleFlowStepOverview(...)` 的真实代码）：

~~~java
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import quick.start.boot.agentplatform.core.AgentQueryResult;
import quick.start.boot.agentplatform.core.BusinessQueryPlanExecutor;

private BusinessQueryPlanExecutor.Plan<String, FlowStepOverview> flowStepOverviewPlan() {
    return new BusinessQueryPlanExecutor.Plan<>(
            MdsCapabilityCatalog.FLOW_STEP_OVERVIEW,
            List.of(
                    new BusinessQueryPlanExecutor.Step<>("flow", Set.of(),
                            context -> flowDetail(context.credential(), context.arguments().get("ident"))),
                    new BusinessQueryPlanExecutor.Step<>("steps", Set.of("flow"), context -> {
                        var flow = onlyRow(context.dependency("flow"), FlowDetail.class);
                        return stepMaster(context.credential(), stepIdents(flow));
                    })),
            this::assembleFlowStepOverview);
}

private AgentQueryResult<FlowStepOverview> assembleFlowStepOverview(
        BusinessQueryPlanExecutor.ResultContext context) {
    var detailResult = context.dependency("flow");
    if (detailResult.total() == 0) {
        return new AgentQueryResult<>(0, List.of(), FLOW_STEP_SOURCE, context.planId(), "matrix");
    }
    var detail = onlyRow(detailResult, FlowDetail.class);
    var stepResult = context.dependency("steps");
    var stepsByIdent = stepResult.rows()
        .stream()
        .map(StepMaster.class::cast)
        .collect(Collectors.toUnmodifiableMap(StepMaster::ident, step -> step, (first, second) -> first));
    var rows = detail.operations()
        .stream()
        .map(operation -> overview(detail.ident(), operation, stepsByIdent.get(operation.stepId())))
        .toList();
    return new AgentQueryResult<>(detail.operationCount(), rows, FLOW_STEP_SOURCE, context.planId(), "matrix");
}
~~~

### 步骤 3：注册白名单查询能力目录（见 [MdsCapabilityCatalog.java](../../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsCapabilityCatalog.java#L32-L66)）

`BusinessQueryCatalog` 集中登记能力 ID、参数正则、路由提示和 handler，并通过 `catalog.plannerDescription()` 自动生成供模型使用的文本目录：

~~~java
import quick.start.boot.agentplatform.core.BusinessQueryCatalog;
import quick.start.boot.agentplatform.core.BusinessQueryCatalog.Capability;

// MdsCapabilityCatalog.create(MdsQueries queries) 中的真实注册方式：
capabilities.add(Capability.singleParameter(
        MdsCapabilityCatalog.LATEST_FLOW,
        "查询或统计最新版流程，可限定流程 ID",
        parameter("流程 ID，可省略", false, IDENT),
        List.of("查询最新版流程", "统计当前最新版流程数量"),
        queries::flows));

capabilities.add(versionedCapability(
        MdsCapabilityCatalog.FLOW_STEP_OVERVIEW,
        "查询指定流程的操作、步骤名称、能力、类型和部署状态",
        "完整流程标识（含版本），例如 B08DDFOXDWOXB.0",
        List.of("查询流程有哪些步骤", "查询每个步骤的能力、类型或部署状态"),
        queries::flowStepOverview));

var catalog = new BusinessQueryCatalog<>(capabilities);
String instructions = catalog.plannerDescription();
~~~

### 步骤 4：Planner 结构化提案 → 服务端校验并执行（见 [MdsAssistant.java](../../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsAssistant.java#L50-L98) 与 [MdsBusinessQuery.java](../../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsBusinessQuery.java#L61-L130)）

1. 在 `MdsAssistant.mdsPlanner(...)` 中配置 `AgentDefinition("mds-query-planner", ...)`，使用 `OllamaChatOptions.builder().disableThinking().format("json").numCtx(contextWindow).numPredict(96)` 与 `ContextBudgetAdvisor`。
2. 在 `MdsAssistant.businessQuery(...)` 中用 `NoOpTemplateRenderer` 与 `AgentPreparationResult.builder().user(input).build()` 装配能力目录与最近历史，调用 `planner.entity(request, MdsBusinessQuery.Proposal.class)` 取得结构化提案。
3. 在 `MdsBusinessQuery.run(...)` 中校验 `intent` / `capability` 合法性及业务标识是否真实出现在当前问题（或允许继承的上一轮唯一版本标识），再通过 `catalog.execute(new Plan(proposal.capability(), arguments), queryCredential)` 执行真实业务查询并返回 `AgentQueryResult<?>`。

## 3. 安全与边界清单

- `BusinessQueryCatalog` 只校验白名单能力 ID 与参数正则；真实行级/字段级数据权限由下游 API 使用当前用户凭据执行。
- 审计库（`JdbcMdsQueryAuditStore`）只记录元数据（requestId、actor、intent、capability、outcome、source、resultCount、durationMs、errorCode），不落库问答正文与结果行；指标端点（`MicrometerMdsQueryMetrics`）仅暴露在 `MDS_MANAGEMENT_BIND:127.0.0.1`、`MDS_MANAGEMENT_PORT:9095`。

## 4. 当前代码能力边界与不足

- **缺少框架级查询目录观察回调**：`BusinessQueryCatalog.execute` 尚未内置框架级的观察/指标扩展接口，审计与 Micrometer 指标目前只在 `samples/mds-assistant`（`MdsWeb.recordAudit`）中手工接线（见 [docs/todo.md](../todo.md)）。
- **租约机制绑定 Servlet `HttpSession`**：`OidcBusinessSessions` 依赖 `jakarta.servlet.http.HttpSession` 与 `WebUtils.getSessionMutex`，无法直接用于纯无状态 WebFlux 或非 Servlet 网关。
- **下游撤销失败无持久化重试**：登出时若下游会话撤销失败，`MdsWeb.revokeAndInvalidate` 会记录告警并继续失效本地会话，但框架不提供持久化撤销重试队列。
- **不支持通用 NL2SQL**：仓库刻意暂缓 NL2SQL，只提供白名单能力目录模式。

## 5. 本地验收与参考源码

~~~powershell
. .\scripts\use-jdk25.ps1
mvn -B -ntp -pl agent-platform-core,agent-platform-identity,samples/mds-assistant -am verify
node --test samples/mds-assistant/src/test/js/app.test.js
~~~

- 参考文档：[公共身份与查询结果模块](../identity-and-query-result.md)、[MDS 助手能力扩展指南](../mds-assistant-capability-guide.md)
- 参考源码：[MdsAssistant.java](../../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsAssistant.java)、[MdsSessions.java](../../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsSessions.java)、[MdsCapabilityCatalog.java](../../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsCapabilityCatalog.java)、[MdsQueries.java](../../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsQueries.java)、[MdsBusinessQuery.java](../../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsBusinessQuery.java)
