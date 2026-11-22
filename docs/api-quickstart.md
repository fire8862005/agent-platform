# Agent 快速开始

先跑离线样例，再按需要增加会话、Web 或任务状态。模块、执行时序和安全边界见[架构文档](architecture.md)。

## 1. 验证接入

使用 JDK 25 和 Maven。在 PowerShell 中点源仓库脚本设置当前终端，再运行 `mvn -version` 确认 Maven 使用 JDK 25：

~~~powershell
. .\scripts\use-jdk25.ps1
~~~

IDEA 的 Maven Runner JRE 也需设为同一 JDK 25。此设置只作用于当前 PowerShell 进程，不更改 Windows 全局 Java 配置。

在仓库根目录运行：

~~~powershell
mvn -B -ntp -pl agent-platform-app -am '-Dtest=SupportConversationHttpExampleTest' '-Dsurefire.failIfNoSpecifiedTests=false' '-Djava.io.tmpdir=target/junit-tmp' test
~~~

这个样例不需要 API Key、模型服务或登录服务。确定性模型和本地 H2 验证同步与 SSE 共用入口、重连续聊、不同主体隔离，以及客户端不能自行选取高权限工具。

要体验浏览器里的订票流程，按 [demo 启动步骤](../agent-platform-app/README.md#启动与请求)启动并访问首页。页面需要本机 Ollama 或已配置模型；航空端是模拟器，身份是固定演示主体。

## 2. 接入 Spring Boot 应用

在本仓库构建可用 `mvn -B -ntp -DskipTests install`。应用引入 `org.dw:quick-start-boot-spring-ai:0.2.0-SNAPSHOT` 和所选模型的 Spring AI starter，使用 Jackson 3 `ObjectMapper`。Web 和任务再分别按需引入同版本的 `quick-start-boot-web`、`quick-start-boot-agent-task-state`。可信 OIDC 身份、下游会话租约与结构化查询结果可分别复用 `quick-start-boot-identity` 和 `quick-start-boot-core`；依赖坐标、代码示例及业务责任边界见[模块接入说明](identity-and-query-result.md)。

~~~java
@Bean
AgentDefinition orderAgent(ChatClient.Builder builder,
        @Qualifier("orderTools") ToolCallbackProvider tools) {
    return AgentDefinition.builder("order", builder.defaultSystem("你是订单助手").build())
        .tools(tools)
        .build();
}
~~~

没工具就省略 `.tools(...)`；按可信请求选工具时用 `.toolResolver(...)`。唯一或 `@Primary` 定义可直接注入 `AgentClient`；多个 Agent 按 ID 路由用 `AgentRuntime`。

~~~java
var request = AgentRequest.of("查询订单 123");
var answer = agent.answer(request);
var events = agent.answerStream(request);

var routed = AgentRequest.builder("查询订单 123").agentId("order").build();
var result = runtime.answer(routed);
~~~

| 需求 | 入口 |
| --- | --- |
| 文本问答 | `answer` / `answerStream` |
| 原生响应、元数据或用量 | `chatResponse` / `chatResponseStream` |
| 结构化结果 | `entity(request, Summary.class)`；应用校验字段，不自动重跑 |
| 视觉输入 | `request.withImage(bytes)`；PNG/JPEG，启用上下文预算时另配多模态估算器 |

## 3. 安全交付与普通多轮会话

~~~java
// 同步 Controller：只交付公开字段，不直接返回内部 Answer。
return AgentPublicAnswer.from(agent.answer(request));

// 流式 Controller：声明 text/event-stream。
return sse.adapt(agent.answerStream(request));
~~~

标准错误映射由应用显式注册 `AgentHttpExceptionHandler` 子类或自行实现。自定义 SSE mapper 也应白名单投影；默认响应不要直接返回工具参数、工具结果或内部 evidence。

普通登录会话不需要任务状态。共享一个 `new AgentConversations("support", memory)`，由服务端根据已认证身份和已授权会话构造 `Key`：

~~~java
var key = new AgentConversations.Key(tenantId, subjectId, conversationId);
var request = conversations.request(key, message, trustedToolContext);
return AgentPublicAnswer.from(agent.answer(request));
~~~

不需要按权限选工具时省略 `trustedToolContext`。该上下文由应用计算，不取客户端自报字段。不要重复安装记忆 Advisor；记忆的存储、保留、删除与完整消息历史由应用决定。

## 4. 有业务状态时再接任务模块

配置时共享 `TaskAgentSupport.of(store, projection)`，用 `support.configure(builder, budgetAdvisor)` 接入逐轮状态投影；每次请求只传由服务端认证并授权的 `TaskKey`：

~~~java
var request = support.request(authorizedTaskKey, conversationId, message);
return sse.adapt(agent.answerStream(request));
~~~

明确的 DTO 补丁用 `directTool`；自然语言字段提议需要证据和澄清时用 `proposalTool`。需要持久等待再引入 `TaskRunStore`：客户端提交快照里的当前 `interactionId`；收到 `INTERACTION_STALE` 时刷新快照、保留草稿，不自动重发。

正常完成只需一次状态与事件提交时，可参照 Legal 的 `TaskRunStreamSupport`。Booking 需要两条领域事件和自定义恢复，使用 `TaskRunLifecycle` 与受管同步工具退出信号：

~~~java
var execution = agent.streamExecution(request);
var events = execution.events();            // 交给 SSE，仅允许订阅一次
var toolsDrained = execution.toolsDrained(); // 独立观察，不启动执行
~~~

断连后也要收尾时，将业务写回接在退出信号之后，写回订阅独立于 SSE，阻塞 JDBC 另行调度。不要把退出信号当作远端交易已回滚。完整路径见 [BookingAssistantService](../agent-platform-app/src/main/java/quick/start/boot/agentplatform/demo/BookingAssistantService.java)。

## 5. 按需运行示例

以下目录是仓库内可运行 demo、业务 Agent 和接入样例的统一入口。按目标场景选择，再从对应说明进入测试、配置或启动步骤。

### 框架 Demo 与业务 Agent

| 场景 | 示例入口 |
| --- | --- |
| Agent 文本、SSE、原生响应、工具治理、准备和委派 | [框架能力 demo](../agent-platform-app/README.md) |
| 订票状态、人工确认、回执和重连恢复 | [Booking Agent](../samples/booking-agent/README.md) |
| 退款政策检索和排障工具按需查询 | [Customer Support Agent](../samples/customer-support-agent/README.md) |
| 案件状态、法规检索和审阅交互 | [Legal Agent](../samples/legal-agent/README.md) |
| MaxKey SSO、真实 MDS 流程/设备查询和跨接口组合查询 | [MDS 助手接入说明](identity-and-query-result.md#按业务能力接入只读查询)、[能力扩展范式](mds-assistant-capability-guide.md)、[MDS 助手启动类](../samples/mds-assistant/src/main/java/quick/start/boot/mdsassistant/MdsAssistant.java) |

### MDS 助手观测

MDS 助手将查询审计写入本地 H2 文件 `target/mds-assistant-audit`。部署时可设置 `MDS_AUDIT_JDBC_URL`、`MDS_AUDIT_DB_USERNAME` 和 `MDS_AUDIT_DB_PASSWORD` 指向批准使用的审计库。审计记录包含 request ID、MDS 账号、planner 意图、能力、结果状态、数据来源、数量、耗时和错误码，不包含问题正文、模型输出或业务数据行。保留期限和审计访问权限由部署及业务方确定。

Prometheus 指标端点为 `http://127.0.0.1:9095/actuator/prometheus`，health 端点为 `http://127.0.0.1:9095/actuator/health`。管理服务默认绑定 `127.0.0.1`，可通过 `MDS_MANAGEMENT_BIND` 和 `MDS_MANAGEMENT_PORT` 配置。只暴露 health 与 Prometheus 指标，health 不返回组件明细；若监控系统位于其他主机，应由部署侧提供受控网络入口。

框架执行指标通过 `AgentExecutionMetrics` 提供通用 recorder，默认不保存正文。检测到 `MeterRegistry` 时自动使用 Micrometer 适配，记录执行耗时、结果状态、工具调用量和已知 token。provider 未返回 usage 时计入 unknown，不能据此估算账单；业务应用决定能力标签、告警阈值、价格和预算口径。

审计和指标落库/记录失败不会改变业务查询响应。实现、测试和字段边界见[身份与查询结果模块说明](identity-and-query-result.md)；通用查询观察接口的条件和状态见[TODO 跟踪文档](todo.md)。

MDS 助手已经实现基于 MaxKey OIDC 身份隔离的持久会话，规则、接口和验收范围见[MDS 助手能力指南](mds-assistant-capability-guide.md)。追问 planner 从数据库直接读取最近 10 个完整轮次，历史读取仍返回保留期内的完整历史。可通过 `MDS_PLANNER_CONTEXT_WINDOW` 设置 planner 上下文窗口，默认值为 8192，系统预留 96 个输出 Token 和 512 个安全余量，估算超预算时在调用模型前停止本次规划。RAG 接入继续暂缓。MDS 与框架事项的状态及部署联调缺口见[TODO 跟踪文档](todo.md)。

### 能力与系统接入样例

| 场景 | 示例入口 |
| --- | --- |
| 持久会话、RAG、pgvector 资料发布和结构化交接 | [Context RAG](../samples/context-rag/README.md) |
| Spring AI 原生本地业务工具 | [Local sample](../samples/local-sample/README.md) |
| 既有 HTTP 业务系统的工具适配 | [Remote sample](../samples/remote-sample/README.md) |
| Agent 连接既有 MCP 服务 | [MCP client](../agent-platform-mcp-client/README.md) |
| 普通 RuoYi 服务通过独立 MCP adapter 提供业务能力 | [RuoYi MCP sample](../samples/ruoyi-mcp-adapter/README.md)、[MCP adapter 模块](../agent-platform-mcp-adapter/README.md) |

MDS 公共身份与查询模块的依赖、代码接线和业务/框架职责边界见[身份与查询结果模块说明](identity-and-query-result.md)。

仓库全量验收（前端回放需要 Node.js）：

~~~powershell
mvn -B -ntp '-Djava.io.tmpdir=target/junit-tmp' verify
node --test agent-platform-app/src/test/js/booking-replay.test.cjs
~~~

依赖已缓存时 Maven 可加 `-o`。不启用 RuoYi 实机环境时相关测试按条件跳过；测试报告在各模块 `target/surefire-reports/`。
