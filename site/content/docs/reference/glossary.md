---
title: "术语速查"
description: "执行、会话、任务与证据的核心概念。"
weight: 10
---

| 术语 | 含义 | 常见边界 |
| --- | --- | --- |
| AgentDefinition | 一个 Agent 的模型客户端与执行规则 | 不携带本次用户输入 |
| AgentRequest | 一次输入及可信请求上下文 | 模型正文不能注入可信身份 |
| AgentClient | 固定定义的执行入口 | 多定义选择使用 AgentRuntime |
| AgentRuntime | 注册表和顶层定义路由 | 子调用不重复顶层路由 |
| AgentRequestContext | 单次执行的上下文与治理状态 | 不能跨请求复用可变执行状态 |
| ExecutionMetadata | 执行、Agent、主体与会话关联 | 不代替认证凭据或记忆键 |
| ToolContext | 服务端注入的可信运行值 | 不同于模型提供的工具参数 |
| ChatMemory | 给模型使用的消息窗口 | 不等于完整历史或业务状态 |
| TaskSnapshot | 结构化任务状态与版本 | 不代替任务访问授权 |
| CAS | 用预期版本控制并发提交 | 冲突需要明确处理 |
| SSE | 服务端事件交付协议 | 持久回放不等于恰好一次交付 |
| toolsDrained | 受管同步工具入口关闭且已入场调用退出 | 不承诺远端异步操作已经停止 |
| 检索证据 | 实际交给模型或执行轨迹的来源 | 有引用不等于语义事实正确 |

接下来可以阅读[系统分层](/docs/architecture/layers/)或[场景选型](/docs/reference/scenario-matrix/)。
