---
title: "会话与历史"
description: "以完整文本轮次管理会话历史，提供版本提交和流式终态暂存能力。"
weight: 40
---

![会话与历史架构](/images/architecture/conversation.svg)
{.architecture-light}

![会话与历史架构](/images/architecture/conversation-dark.svg)
{.architecture-dark}

## 主流程

1. **读取近期轮次**：按会话加载快照与预期版本，入口为 `ConversationHistoryStore`。
2. **准备和执行本轮**：将文本历史投影进当前请求，入口为 `ConversationSupport`。
3. **成功提交完整轮次**：按预期版本追加，拒绝并发覆盖，入口为 `JdbcConversationHistoryStore`。

## 应用需要提供

- 可信会话归属、会话标识和历史存储。
- 模型执行逻辑、轮次保留与并发冲突处理策略。

## 能力边界

只保存普通文本会话；审批、外部操作回执和跨进程流程恢复使用独立机制。

## 直接依赖

Maven 坐标：`org.dw:quick-start-boot-agent-conversation`。

| 依赖 | 类型 |
| --- | --- |
| [quick-start-boot-spring-ai](/docs/architecture/modules/spring-ai/) | 平台模块 |
| `spring-jdbc` | 外部库或业务样例 |

## 实现入口

| 类或接口 | 用途 |
| --- | --- |
| [ConversationHistoryStore](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-conversation/src/main/java/quick/start/boot/agentplatform/conversation/ConversationHistoryStore.java) | 读取近期轮次 |
| [ConversationSupport](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-conversation/src/main/java/quick/start/boot/agentplatform/conversation/ConversationSupport.java) | 准备和执行本轮 |
| [JdbcConversationHistoryStore](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-conversation/src/main/java/quick/start/boot/agentplatform/conversation/JdbcConversationHistoryStore.java) | 成功提交完整轮次 |
| [ConversationHistoryStore](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-conversation/src/main/java/quick/start/boot/agentplatform/conversation/ConversationHistoryStore.java) | 存储边界 |
| [ConversationSupport](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-conversation/src/main/java/quick/start/boot/agentplatform/conversation/ConversationSupport.java) | 流式交付 |

## 继续阅读

- [持久会话与内存记忆](/docs/concepts/conversations/)
- [多轮与历史](/docs/scenarios/04-conversations-and-history/)
