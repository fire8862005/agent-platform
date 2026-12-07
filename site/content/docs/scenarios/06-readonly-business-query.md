---
title: "06 · 只读与组合查询"
description: "能力契约、定向查询、固定依赖计划与授权。"
weight: 60
---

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

### 步骤 1：解析 OIDC 身份并管理下游会话租约（见 [MdsSessions.java](https://github.com/fire8862005/agent-platform/blob/main/samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsSessions.java#L46-L58)）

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

### 步骤 2：声明固定步骤与业务边界

框架的 [BusinessQueryPlanExecutor](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-core/src/main/java/quick/start/boot/agentplatform/core/BusinessQueryPlanExecutor.java) 顺序执行应用声明的步骤，传递已声明依赖与同一凭据，检查整单 deadline。业务负责关联标识、去重、调用数上限、缺失和异常语义。模型只选择白名单能力与参数。

本轮 [MdsLrcpEdcOverview](https://github.com/fire8862005/agent-platform/blob/main/samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsLrcpEdcOverview.java) 的真实计划声明节选如下；完整实现中的 `references`、`read`、`assemble` 分别负责关联集校验、复用原子查询及公开投影：

~~~java
static Plan<String, DetailOverview> plan(MdsQueries queries, MdsObjectType.ResolvedObjectRef ref) {
        return new Plan<>(CAPABILITY, List.of(new Step<>("lrcp", Set.of(), context -> {
            var parent = queries.fetchLogicalRecipeReadModel(ref, context.credential());
            return internal(parent.stream().toList());
        }), new Step<>("edc", Set.of("lrcp"), context -> {
            var parent = context.dependency("lrcp");
            if (parent.total() == 0) return internal(List.of());
            var lrcp = MdsQueries.onlyRow(parent, MdsQueries.LogicalRecipeReadModel.class);
            var references = references(lrcp);
            var objects = references.stream().map(reference -> read(queries, context.credential(), reference)).toList();
            return internal(objects);
        })), MdsLrcpEdcOverview::assemble);
    }
~~~

[MdsQueries.lrcpEdcOverview](https://github.com/fire8862005/agent-platform/blob/main/samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsQueries.java) 通过已有 `executeComposite` 执行该计划，绑定一个默认 20 秒整单预算。关联按“对象类型＋标识”去重，上限 10 个；超过时在首次子查询前拒绝，最多 11 次下游调用。默认设置提供 Plan / Spec，特殊机台设置只提供 Spec；不推断 Plan，也不继续读取 Formula、前置 Plan 或其他引用。保留 LRCP 原始设置；子对象缺失记为明确提示，权限、畸形响应、对象不匹配及超时均使整单失败。每个子表最多展示 50 行，保留真实总数和截断提示。

同一接入方式也用于 [MdsRouteStepOverview](https://github.com/fire8862005/agent-platform/blob/main/samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsRouteStepOverview.java)：先读 Route，再仅按实际 `stepIdent` 批量读取 Step。最多 50 个去重完整标识、2 次业务读取，共享默认 20 秒整单预算；保持操作顺序、重复操作和默认配方 / EDC 引用，不继续展开。显示“已关联 / 未配置步骤 / 未返回步骤”，按操作数统计，最多展示 50 行且不截断查询关联集。父缺失返回空；超限、非法关联、权限拒绝、畸形响应和超时整单失败。Route 使用 `Route_Search`，Step 批量端点使用 `Flow_Modelling`，均由下游校验；框架注册不授予权限。

[MdsCpoConfiguredOverview](https://github.com/fire8862005/agent-platform/blob/main/samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsCpoConfiguredOverview.java)沿相同方式读取 CPO 实际配置的 LRCP / EDC Plan / Spec：完整关联先校验，按类型＋规范查询标识去重，最多 10 个子对象 / 11 次读取，共享默认 20 秒预算。保留操作顺序与原始配置，精确子对象缺失提示，权限、畸形响应、超限和超时整单失败；Route / Step、LRCP 内部引用和 Formula 不展开。父权限为 `U_Cpo_Flow_Query`，子权限为 `Logical_Recipe_Search` / `EDC_Plan_Search` / `EDC_Specifications_Search`。与 LRCP 组合共用的关联详情展示集中在已有纯投影层；框架无需新扩展点。

### 单对象有界历史

`route.history` 是简单单服务查询：按 Route 完整标识查询 `/api/PC02/SvcGetObjectHistory` 的服务端第一页（固定 20 条），使用既有 `Route_History` 下游权限，并校验页号、总页数、返回标识与请求一致。只投影历史时间、事务、状态和差异标志；不暴露操作者、historyId、历史快照、旧关联标识或自动翻页。它复用能力目录、授权、延迟凭据与确定性投影，不需要新框架抽象。HistoryDiff 按 historyId 查询但尚未证实对象归属校验，因此不注册。

### 步骤 3：将业务能力装配为统一契约

[MdsCapabilityCatalog](https://github.com/fire8862005/agent-platform/blob/main/samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsCapabilityCatalog.java) 当前为全部 41 项使用同一种 [MdsQueryContract](https://github.com/fire8862005/agent-platform/blob/main/samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsQueryContract.java)，包含 29 项单项查询、11 项固定组合和 1 项横向查询，统一派生参数 Schema、领域校验、分类、说明、执行绑定和结果摘要。相对原 38 项，新增 `reason_code.detail`、`message_code.detail`、`cda_code.detail` 三项复合标识详情，MCP 仍只暴露原两项；[整批行为测试](https://github.com/fire8862005/agent-platform/blob/main/samples/mds-assistant/src/test/java/quick/start/boot/mdsassistant/MdsCodeDetailsBatchTest.java)固定校验数量和暴露集。固定组合的实际声明如下；同形主数据由 MdsMasterData 成组派生同一契约：

~~~java
entries.add(MdsQueryContract.targeted(LRCP_EDC_OVERVIEW,
                "组合查询指定逻辑配方实际关联的 EDC Plan 量测项和 EDC Spec 规格上下限；不继续展开公式或其他对象", MdsQueryContract.Shape.FIXED_COMPOSITE,
                MdsQueryContract.object(MdsObjectType.LRCP, "LRCP 标识（保持用户原话，不擅自补 .0）"),
                List.of("查看逻辑配方关联 EDC 计划及规格明细", "查询 LRCP 的量测项和规格上下限"), queries::lrcpEdcOverview,
                (data, ident) -> "逻辑配方 " + detailIdent(data, ident) + " 的 EDC 计划与规格关联见下方。"));
~~~

输入目标已在契约中声明 MdsObjectType.LRCP，Schema 与签发凭据前的版本规则均从此派生，无须再维护一份能力 ID 到类型的映射。无版本流程 ID 用 identifier，关联查询用 relatedTarget，其余精确对象用 object；形态按详情、对象列表、有界历史、固定组合或关联报告声明。保留各自的真实领域适配。启动装配通过 `Assembly.metadata()` 提供不含 handler 的只读视图，通过 `plannerExecutor()` / `exposedExecutor(scope)` 派生受限执行器；业务代码无需维护第二份工具目录。新增业务能力不自动增加 MCP 暴露项，也不自动授予任何账号权限。

### 步骤 4：按入口需要接入 Planner 和 HTTP

[MdsAssistant](https://github.com/fire8862005/agent-platform/blob/main/samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsAssistant.java) 负责模型调用与严格结构化提案转换；[MdsBusinessQuery](https://github.com/fire8862005/agent-platform/blob/main/samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsBusinessQuery.java) 验证提案与显式 scope，交由 `PlannerBusinessQueryExecutor` 校验本次目录、参数和领域规则，再执行账号能力授权、兑换当前用户凭据和查询。自然语言理解与历史指代由模型负责，程序不匹配关键词或补对象参数。提案协议见[设计说明](/docs/reference/proposal-design/)。

接入新业务只需实现三处：受认证身份到下游凭据的兑换、具有明确参数与权限的单项读取、业务目录注册；确有多步意图时再声明固定组合计划。HTTP/SSE 复用现有 Web 接线。先完成下一节的离线验证，再按需验证真实模型和真实数据权限。

## 3. 安全与边界清单

- `BusinessQueryCatalog` 校验白名单能力 ID、参数格式与中立 Schema；MDS 业务入口额外验证显式范围与账号能力授权；真实行级/字段级数据权限由下游 API 使用当前用户凭据执行。
- 审计库（`JdbcMdsQueryAuditStore`）只记录元数据（requestId、actor、intent、capability、outcome、source、resultCount、durationMs、errorCode），不落库问答正文与结果行；指标端点（`MicrometerMdsQueryMetrics`）仅暴露在 `MDS_MANAGEMENT_BIND:127.0.0.1`、`MDS_MANAGEMENT_PORT:9095`。

## 4. 当前代码能力边界与不足

- **缺少框架级查询目录观察回调**：`BusinessQueryCatalog` 尚未内置框架级的观察/指标扩展接口，审计与 Micrometer 指标目前只在 `samples/mds-assistant`（`MdsWeb.recordAudit`）中手工接线（见 [docs/todo.md](https://github.com/fire8862005/agent-platform/blob/main/docs/todo.md)）。
- **租约机制绑定 Servlet `HttpSession`**：`OidcBusinessSessions` 依赖 `jakarta.servlet.http.HttpSession` 与 `WebUtils.getSessionMutex`，无法直接用于纯无状态 WebFlux 或非 Servlet 网关。
- **下游撤销失败无持久化重试**：登出时若下游会话撤销失败，`MdsWeb.revokeAndInvalidate` 会记录告警并继续失效本地会话，但框架不提供持久化撤销重试队列。
- **不支持通用 NL2SQL**：仓库刻意暂缓 NL2SQL，只提供白名单能力目录模式。

## 5. 本地验收与参考源码

本类成组验收：`python scripts/verify-scenarios.py 06`；环境、报告判定和全部场景入口见[全场景离线验收](/docs/reference/scenario-matrix/#全场景离线验收)。以下命令用于进一步定向排查。

先运行固定组合与 Route 有界历史的离线接入测试；使用确定性结构化提案和受控 HTTP 下游，无需配置或等待真实模型、OIDC / MDS 服务。测试从受限目录和 Planner 两个入口检查成功、缺失、拒绝、范围及预算；模拟凭据只用于测试，生产入口仍须执行身份与能力授权。

~~~powershell
. ./scripts/use-jdk25.ps1
mvn -o -B -ntp -pl samples/mds-assistant -am '-Dtest=MdsLrcpEdcOverviewTest,MdsRouteStepOverviewTest,MdsCpoConfiguredOverviewTest,MdsRouteHistoryTest,MdsRelatedSummaryTest,MdsCnImpactOverviewTest,MdsFabDetailTest' '-Dsurefire.failIfNoSpecifiedTests=false' '-Djava.io.tmpdir=target/junit-tmp' test
~~~

代码入口：[LRCP / EDC 离线测试](https://github.com/fire8862005/agent-platform/blob/main/samples/mds-assistant/src/test/java/quick/start/boot/mdsassistant/MdsLrcpEdcOverviewTest.java)、[Route / Step 离线测试](https://github.com/fire8862005/agent-platform/blob/main/samples/mds-assistant/src/test/java/quick/start/boot/mdsassistant/MdsRouteStepOverviewTest.java)、[CPO 配置离线测试](https://github.com/fire8862005/agent-platform/blob/main/samples/mds-assistant/src/test/java/quick/start/boot/mdsassistant/MdsCpoConfiguredOverviewTest.java)、[Route 历史离线测试](https://github.com/fire8862005/agent-platform/blob/main/samples/mds-assistant/src/test/java/quick/start/boot/mdsassistant/MdsRouteHistoryTest.java)、[关联摘要行为测试](https://github.com/fire8862005/agent-platform/blob/main/samples/mds-assistant/src/test/java/quick/start/boot/mdsassistant/MdsRelatedSummaryTest.java)。Route 历史固定读取服务端第一页、最多 20 条，只投影时间、事务、状态和差异标记；历史差异查询因对象归属校验未核实暂不开放。[CN 影响面离线测试](https://github.com/fire8862005/agent-platform/blob/main/samples/mds-assistant/src/test/java/quick/start/boot/mdsassistant/MdsCnImpactOverviewTest.java)覆盖 CN → 白名单对象关联报告的一层固定组合，使用应用侧接受上限与共享预算；服务端无分页、Recipe 命名空间不完整时拒绝。[Fab 离线测试](https://github.com/fire8862005/agent-platform/blob/main/samples/mds-assistant/src/test/java/quick/start/boot/mdsassistant/MdsFabDetailTest.java)验证厂务域定向单对象接入，无需新增框架接口；只读明确 Fab 主数据，不展开组织或关联对象。[主数据整批测试](https://github.com/fire8862005/agent-platform/blob/main/samples/mds-assistant/src/test/java/quick/start/boot/mdsassistant/MdsMasterDataBatchTest.java)以一份业务侧契约同时接入厂务与耐用品等十项单对象读取，Fab 同时复用共享路径；直接复用既有目录、可信身份、延迟凭据与 detail 投影，不新增公共框架机制。以下命令用于扩大回归范围：

~~~powershell
. .\scripts\use-jdk25.ps1
mvn -B -ntp -pl agent-platform-core,agent-platform-identity,samples/mds-assistant -am verify
node --test samples/mds-assistant/src/test/js/app.test.js
~~~

- 参考文档：[公共身份与查询结果模块](/docs/concepts/identity/)、[MDS 助手能力扩展指南](/docs/reference/mds-capabilities/)
- 参考源码：[MdsAssistant.java](https://github.com/fire8862005/agent-platform/blob/main/samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsAssistant.java)、[MdsSessions.java](https://github.com/fire8862005/agent-platform/blob/main/samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsSessions.java)、[MdsCapabilityCatalog.java](https://github.com/fire8862005/agent-platform/blob/main/samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsCapabilityCatalog.java)、[MdsQueries.java](https://github.com/fire8862005/agent-platform/blob/main/samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsQueries.java)、[MdsBusinessQuery.java](https://github.com/fire8862005/agent-platform/blob/main/samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsBusinessQuery.java)
