# MCP Agent 客户端

可选制品 `org.dw:quick-start-boot-mcp-client`，包名 `quick.start.boot.agentplatform.mcp.client`。面向已有 Streamable HTTP MCP 服务，统一连接配置、每次执行的身份凭据、工具范围、元数据和资源生命周期；底层仍使用官方 MCP Java SDK 与 Spring AI `SyncMcpToolCallbackProvider`。

完整范式、可复制的装配代码、本机与生产链路见 [统一 MCP 接入指南](../docs/mcp-integration.md)。普通 HTTP 业务系统的服务端边界见 [MCP 适配模块](../agent-platform-mcp-adapter/README.md)。两个模块可分别使用，客户端不依赖适配模块或 RuoYi。

| 入口 | 职责 |
| --- | --- |
| `agent.platform.mcp.client` | 可信连接地址、超时、工具和元数据白名单，`enabled=true` 显式启用 |
| `McpTokenResolver` | 按连接名及可信执行主体获取短期 MCP token，业务应用实现 |
| `McpAccessToken` | Bearer 格式与到期校验，诊断脱敏 |
| `McpAgentTools.prepare("business")` | 每次执行或订阅创建独立连接、初始化、发现工具、登记关闭所有权 |
| `McpAgentTools.resolve` | 将本次准备的原生工具交给平台现有治理，显式绑定 Agent |
| `McpConnectionException` | 连接名、`CREDENTIAL / INITIALIZE / DISCOVER` 阶段、异常类型，不包含原响应或 token |

每次执行独立连接，正常结束、异常、超时或取消时调用 SDK 关闭，不共享跨用户会话、不缓存 token、不自动重试业务操作。SDK 异步发出会话 DELETE；远端副作用和会话过期策略由服务端负责。高频服务可评估原生 SDK 的主体隔离池，但需自己承担凭据轮换和回收责任，不把固定凭据 Client 当成多用户默认入口。

测试使用真实 HTTP JSON-RPC 服务替身和平台执行器，运行 `mvn -pl agent-platform-mcp-client -am test`。包含用户/租户并发隔离、重复订阅、证据、取消、期限、部分准备失败、元数据和装配边界。
