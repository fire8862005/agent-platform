# MCP、并行委派与跨轮任务

这三项能力复用现有 Agent 定义、托管执行和工具回调。并行及续传示例使用确定性模型，可以离线运行；MCP 示例通过显式 profile 连接应用指定的服务。

## MCP 官方客户端

普通业务系统无需引入 AI 组件。完整的 `Agent → MCP 适配服务 → RuoYi HTTP API` sample、独立 MySQL/Redis 启动及真实联调见 [RuoYi 接入样例](../samples/ruoyi-mcp-adapter/README.md)。RuoYi 只保留现有业务接口，MCP 适配位于独立进程。

demo 依赖 Spring AI 1.1.8 的 `spring-ai-mcp`，使用官方 MCP Java SDK Client 和 `SyncMcpToolCallbackProvider`。平台没有自行实现 MCP 协议、Schema 转换或工具循环。这里的 Provider 位于 Agent 侧：它把远程 MCP Server 发现到的工具转换成 Spring AI ToolCallback，再交给平台 Agent 治理。

适配服务侧的职责不同。RuoYi sample 使用 MCP Server 自动配置和 `MethodToolCallbackProvider`，把本地定义的、带业务语义的工具发布成 MCP 工具；它不是用来替代 Agent 侧的 `SyncMcpToolCallbackProvider`。Sync/Async Provider 应按所用原生 MCP Client 选择；两者最终都适配 Spring AI 工具回调，切换 Provider 不会自动让下游阻塞 REST 调用变成非阻塞。平台同时提供同步和流式执行入口。

在仓库根目录安装模块，再启用 profile；替换为自己的可信服务地址，服务需提供 Streamable HTTP `/mcp` 端点：

```powershell
mvn -pl agent-platform-demo-app -am install '-DskipTests'
mvn -f agent-platform-demo-app/pom.xml spring-boot:run '-Dspring-boot.run.profiles=runtime-examples,mcp-example' '-Dspring-boot.run.arguments=--sample.mcp.base-url=http://127.0.0.1:18080'
```

调用 `POST /api/examples/runtime/mcp`，JSON 请求体为 `{"message":"使用可用工具回答问题"}`。需要在线模型和 MCP 服务；默认启动不创建 MCP Client、不连接远端。Client 初始化失败关闭连接，应用退出时关闭 Client。连接超时 5 秒、请求超时 10 秒，Agent 自身仍受执行期限约束。

完整实现见 [DemoMcpConfiguration](../agent-platform-demo-app/src/main/java/quick/start/boot/agentplatform/demo/config/DemoMcpConfiguration.java)。生产应用应根据可信调用主体在 resolver 中过滤 provider 的候选工具，并按部署配置原生 Client 的认证、TLS 和超时。多个远程 MCP 服务按服务端点建立 Client/Provider，再作为多个工具组交给 resolver；不需要为每个远程工具或业务 URI 手写一套 MCP 包装。

demo 可通过 `SAMPLE_MCP_TOKEN` 为当前单主体 Client 配置 Bearer 凭据。多用户应用须由认证入口选择对应主体的 Client/Provider，不能共用这个固定 demo 身份。MCP token 与下游业务 token 必须分别校验和管理，不把业务 token 直接当成另一个服务的访问凭据。RuoYi sample 的逐请求绑定、过期撤销和真实角色/数据范围验证见其说明。

必须显式配置 `toolContextToMcpMetaConverter`。官方默认转换器会尝试转发整个 ToolContext，其中的平台执行上下文无法直接序列化，也可能包含不应发送的业务字段。示例仅允许字符串 `requestRef` 进入 MCP `_meta`；不需要元数据时使用 `ToolContextToMcpMetaConverter.noOp()`。身份认证使用原生传输的认证机制，不依靠把整个 ToolContext 发给服务端。

[McpIntegrationTest](../agent-platform-demo-app/src/test/java/quick/start/boot/agentplatform/demo/McpIntegrationTest.java) 使用真实官方 Client、HTTP 传输及 provider，对接随机本地端口的 JSON-RPC 协议替身，验证初始化、发现与 Schema、工具筛选、参数、元数据白名单、重复执行证据、协议错误及取消本地等待。它没有验证外部服务的 OAuth、SSE 重连、服务端会话恢复或远端副作用撤销。

### 大量业务 URI 的适配边界

不要提供一个让模型提交任意 `method/path/query/body` 的通用 HTTP 工具。这样会把 RuoYi 的权限、数据范围、敏感字段和审计边界降级成字符串约定，也无法生成稳定的工具 Schema。适配服务应按业务域拆分工具类，每个方法表达一个可授权的业务操作；所有方法共享一个出站 API Client，统一处理认证、超时、重定向、RuoYi 响应信封、错误脱敏和重试边界。

RuoYi sample 中的 [RuoyiApiClient](../samples/ruoyi-mcp-adapter/src/main/java/quick/start/boot/agentplatform/sample/ruoyi/RuoyiApiClient.java) 就是这个边界，[RuoyiDepartmentTools](../samples/ruoyi-mcp-adapter/src/main/java/quick/start/boot/agentplatform/sample/ruoyi/RuoyiDepartmentTools.java) 只负责部门业务参数、结果白名单和 MCP Schema。新增几十个接口时按 `UserTools`、`OrderTools` 等业务域复用该 Client；需要组合多个 URI 时新增有明确名称、固定输入输出和总预算的组合工具，内部编排多个业务 Client 调用，不把 URI 列表暴露给模型。内部每次调用都使用同一可信用户委托，组合操作不会获得额外权限；总期限、调用次数和部分失败策略由组合工具显式控制，平台不会自动感知单个 MCP 工具内部的 HTTP 调用数量。

## 受控并行子 Agent

在 Runtime 托管执行中，从当前上下文调用：

```java
var results = context.callAgents(List.of(
    AgentRequest.builder("分析第一部分").agentId("worker").build(),
    AgentRequest.builder("分析第二部分").agentId("worker").build()),
    2, AgentChildFailureMode.COLLECT);
```

所有目标都必须已由本轮选中的 `AgentDelegationTool` 声明，整批在启动前检查。并发上限必须为正数，由可信业务代码设置；它限制当前批次的活动子调用，递归调用的不同批次没有全局并发上限。共享子调用预算仍限制整个执行树。空列表返回空结果。

结果按输入顺序返回，`AgentChildResult.Success` 提供 index、agentId 和原生响应，`Failure` 提供对应异常。`FAIL_FAST` 在一个子调用失败后取消其他活动等待，停止排队项；`COLLECT` 收集单项失败并继续其他请求。父执行取消或期限耗尽始终终止整批。失败中可能有业务异常细节，交付层应转换成自己的错误协议。

每个子调用完成后立即释放并发名额，排队任务可继续启动，最终汇总时才恢复输入顺序。首个任务较慢不会占住其他已完成任务的名额。子执行观测显式关联父执行观测，与执行 ID 的父子关系一致；异步线程中的空观测不会覆盖这个关联。

并行入口复用 `callAgent` 的目标门禁、父子 ID、身份关联、期限、预算和取消。各子执行独立上下文、证据和生命周期；子模型摘要不自动成为父执行的事实证据。可变 ToolContext 值应由每个子请求的 `toolContextFactory` 创建，不跨分支共享可变对象。调用是阻塞式等待，适合既有同步工具，不应在 Reactor event-loop 中调用。

## 跨轮共享作用域

`AgentExecutionScope` 表示一个进程内任务的累计调用上限与绝对期限。超时从构造时开始计算，覆盖轮次间隔和 Runtime 查询。`maxRounds` 包含首轮；工具和子调用计数累计覆盖所有轮次及后代，深度从每轮根执行计算。它叠加在全局、定义、请求及祖先限制之上，任何较严格的上限都仍生效。

```java
try (var scope = new AgentExecutionScope(Duration.ofSeconds(30),
        new AgentExecutionLimits(20, 8, 2), 3)) {
    var result = scope.run(
        round -> AgentRequest.builder("本轮任务 " + round).agentId("coordinator").build(),
        runtime::chatResponse,
        continuation); // BoundedExecutionLoop.Continuation<ChatClientResponse>
}
```

`run` 是同步顺序编排：自动把请求绑定到同一作用域，继续判断和下一轮准备由业务提供。用于流式轮次时，`execute` 应等待该轮终止后再返回（例如在非 event-loop 编排线程使用 `blockLast`），不能直接返回未订阅的 `Flux`。也可以不使用 `run`，手动用 `.executionScope(scope)` 绑定请求并按业务顺序订阅。每次根执行实际订阅都消耗一轮，重复订阅也消耗；进入执行器前失败的注册表查询不消耗轮次。一次作用域只承载一个活动根执行，拒绝并发根请求，子调用可并行且不额外消耗根轮次。作用域是一次任务的资源，不应复用到新的任务。

子执行自动继承父作用域，不能换成另一个作用域。每轮独立创建 AgentRequestContext、证据和业务生命周期。拒绝尝试已扣减的预算不退还；不自动重试、不回滚副作用。手动超过轮次或调用预算抛错；`run` 正常达到配置轮次时返回 LIMIT_REACHED。关闭作用域幂等，阻止后续执行并取消活动模型、工具及查询的本地等待；不保证不可中断 I/O 或远端计算停止。

绝对期限不会因持续流输出、下一轮请求或新子调用而刷新。scope.run 会在继续判断与 prepareNext 前后核对期限；回调阻塞时不会由框架强行中断，应主动检查 `scope.ensureActive()` 并为 I/O 设置不超过剩余期限的超时。生命周期 onStart 与终态清理仍保留原有等待边界，不保证阻塞钩子在截止时返回；应用应对钩子中的 I/O 单独限时。作用域没有持久化、跨进程恢复、可靠投递或 DAG 调度。

## 离线验证

[ParallelAgentExample](../agent-platform-demo-app/src/main/java/quick/start/boot/agentplatform/demo/ParallelAgentExample.java) 可直接运行 main，演示两轮任务、每轮两个受限并行子调用和累计预算。输出 `rounds=2; results=[[first, second], [first, second]]`。

```powershell
mvn -o -B -ntp -pl agent-platform-demo-app -am test '-Dtest=McpIntegrationTest,ParallelAgentTest,ExecutionScopeTest,ParallelExampleTest' '-Dsurefire.failIfNoSpecifiedTests=false'
```

并行测试用同步门闩验证实际重叠、峰值并发、顺序及取消，作用域测试验证跨轮工具/子调用预算、深度、查询与轮间期限、独占根执行及重复订阅。
