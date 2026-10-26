# Spring AI Adapter

这一层只负责把 ChatClient 接入平台。不要把权限、MCP 协议、数据库和业务规则放进 ChatClient 调用代码；它们属于 core 的执行策略或具体 Tool Adapter。

`AgentChatService` 每次请求创建证据轨迹，再用 `GatewayToolCallback` 把 `RegisteredTool` 转成 Spring AI 回调。通过 `.toolCallbacks(...)` 显式注册，确保执行都经过网关；不要另用 `.tools(bean)` 注册同一业务能力来绕过网关。

Spring AI 负责发送工具描述、执行模型请求的回调、将结果回传模型。平台负责授权、执行证据和回答拦截。`TOOL_RESULT_AVAILABLE` 只说明取得结果，不证明模型摘要逐句可信。

`answer` 为同步调用，`answerStream` 返回惰性的 `Flux<StreamChunk>`；两者复用工具注册和最终回答策略。流式只放行取得工具证据后的正文，并以含完整 `Answer` 的最后一条 chunk 表示完成。取消直接传向上游，失败不会被转成成功结果。
