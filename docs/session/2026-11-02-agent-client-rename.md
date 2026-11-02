# AgentClient 命名收敛（2026-11-02）

将已绑定 `AgentDefinition` 的调用入口从 `AgentChatService` 重命名为 `AgentClient`，工厂从 `AgentChatServiceFactory` 重命名为 `AgentClientFactory`。

`AgentClient` 更准确地表示“调用一个已绑定 Agent 的客户端”，与 Spring AI 的 `ChatClient` 分层明确；`AgentRuntime` 继续负责按 ID 路由和受限子 Agent 委派，`AgentRequestExecutor` 继续负责任意自定义操作的执行治理。

本次同步更新平台自动配置 Bean 名、demo、agent-learning、Lingclaw、测试和文档。没有保留旧类型别名，属于破坏式 API 重命名。
