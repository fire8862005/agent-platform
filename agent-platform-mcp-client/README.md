# MCP Agent 客户端

可选制品 `org.dw:quick-start-boot-mcp-client`，包名 `quick.start.boot.agentplatform.mcp.client`。统一连接配置、每次执行的身份凭据、工具范围、元数据和资源生命周期；默认接入 Streamable HTTP/Bearer，也可用工厂扩展原生同步 Client 的创建。底层仍使用官方 MCP Java SDK 与 Spring AI `SyncMcpToolCallbackProvider`。

完整范式、可复制的装配代码、本机与生产链路见 [统一 MCP 接入指南](../docs/mcp-integration.md)。普通 HTTP 业务系统的服务端边界见 [MCP 适配模块](../agent-platform-mcp-adapter/README.md)。两个模块可分别使用，客户端不依赖适配模块或 RuoYi。

| 入口 | 职责 |
| --- | --- |
| `agent.platform.mcp.client` | 可信连接地址、超时、工具和元数据白名单，`enabled=true` 显式启用 |
| `McpTokenResolver` | 按连接名及可信执行主体获取短期 MCP token，业务应用实现 |
| `McpAccessToken` | Bearer 格式与到期校验，诊断脱敏 |
| `McpClientFactory` | Spring Bean 扩展入口，按连接和可信主体创建本次执行独占、未初始化的原生 `McpSyncClient` |
| `DefaultMcpClientFactory` | 默认 Streamable HTTP/Bearer 实现；启动时校验支持范围和地址安全 |
| `McpAgentTools.prepare("business")` | 每次执行或订阅创建独立连接、初始化、发现工具、登记关闭所有权 |
| `McpAgentTools.resolve` | 将本次准备的工具交给平台治理，托管调用错误在 SDK 调用边界收敛，显式绑定 Agent |
| `McpConnectionException` | 连接名、阶段、安全失败分类、可用的结构化 HTTP 状态、外层及根异常类型，不包含原响应或 token |

每次执行独立连接，正常结束、异常、超时或取消时调用 SDK 关闭，不共享跨用户会话、不缓存 token、不自动重试业务操作。SDK 异步发出会话 DELETE；远端副作用和会话过期策略由服务端负责。高频服务可评估原生 SDK 的主体隔离池，但需自己承担凭据轮换和回收责任，不把固定凭据 Client 当成多用户默认入口。

`transport` 默认 `streamable-http`，`authentication` 默认 `bearer`。默认工厂对其他值在启动时明确报错，并提示提供 `McpClientFactory` Bean；未知配置字段也会绑定失败，避免把拼写错误当成默认配置继续运行。自定义工厂不强制提供 HTTP URL 或 `McpTokenResolver`，认证、传输与其专属配置由工厂负责；工具白名单、命名、元数据边界、初始化、发现和回收继续由公共层执行。此入口只接受同步 Client，不是全套协议实现或 Async Client 适配器。

每阶段记录 `agent.mcp.stage.start/end`，包含 `executionId / connection / stage`；结束记录还包含 `outcome / durationMs / durationNs`。阶段为 `CREATE / CREDENTIAL / INITIALIZE / DISCOVER`；默认工厂在 `CREATE` 内执行 `CREDENTIAL`，两者耗时重叠，不能相加。自定义工厂只有公共的创建、初始化、发现阶段，不虚构凭据子阶段。成功发现另记 `agent.mcp.tools.discovered` 的白名单内 `toolCount`。用执行标识关联平台终止和工具调用日志，可区分慢在取凭据、建连握手、发现还是实际业务工具调用。

开始后尚未出现结束的阶段可定位正在等待的准备动作；若外部实现一直忽略中断并不返回，只有开始日志和平台期限/取消结果，不保证立即出现结束日志。耗时使用单调时钟，日志不包含 token、用户、租户、地址、参数或原始异常内容。`CREATE` 计时包含工厂调用及移交资源的本地检查，不包含后续 `INITIALIZE`。

准备失败记录 `agent.mcp.connection.failed`，携带与平台终止日志相同的 `executionId`、`connection / stage / category / httpStatus / errorType / rootCauseType`。分类为 `CREDENTIAL / HTTP / TIMEOUT / NETWORK / TLS / CANCELLED / PROTOCOL / TRANSPORT / UNKNOWN`，以有类型的 cause 为依据，最多遍历 16 层并防循环。无法识别的凭据阶段失败归为 `CREDENTIAL`，其他阶段为 `UNKNOWN`；分类仅用于排查，不改变执行结果或触发重试。

`httpStatus` 只从 Spring `RestClientResponseException` 的状态字段提取，客户端模块显式依赖 `spring-web` 以支持常用凭据 HTTP Client 的异常；不启用 Web 服务。当前 MCP SDK 部分 HTTP 拒绝仅提供异常消息，此时状态保持 `null`，不把消息中的“401/403”等文字当成可信字段。不会保留原始 cause、正文、headers 或协议错误 data；`rootCauseType` 在超深链中表示有界遍历到的最后一个类型。

测试使用真实 HTTP JSON-RPC 服务替身和平台执行器，运行 `mvn -pl agent-platform-mcp-client -am test`。包含用户/租户并发隔离、重复订阅、证据、取消、期限、部分准备失败、元数据和装配边界。

托管工具调用继续使用官方 Provider 的发现结果、工具名、Schema 和 metadata 定义；实际调用由局部错误边界使用原生 SDK `callTool` 执行。原因是当前 Spring AI 1.1.8 官方回调会在抛出异常前记录远端错误正文或原始异常，外层 catch 无法收回已经写出的日志。此边界只接管工具调用，不装饰全部 SDK API，也不修改全局日志级别。

失败记录 `agent.mcp.tool.failed`，包含 `executionId / connection / tool / reason / category / httpStatus / errorType / rootCauseType`。`reason` 为 `REMOTE_ERROR`（远端 `isError=true`，不读取正文）、`CLIENT_ERROR`（参数解析、调用失败或缺失结果）、`RESULT_ERROR`（成功结果序列化失败）。有原始异常时复用连接错误的安全分类；远端业务错误没有这些结构化原因，相关字段为 null。对外异常只含执行、连接、工具与原因，不保留原始异常链；平台仍记录失败 evidence。成功仍返回官方回调语义的 `content` JSON，不新增结果格式。

该边界仅适用于 `McpAgentTools` 托管入口；直接使用原生 Provider 不自动获得此错误收敛。SDK transport、HTTP wire、业务自定义工厂及成功业务结果中的敏感内容不在这个错误边界的治理范围，需使用对应组件的日志和输出策略。
