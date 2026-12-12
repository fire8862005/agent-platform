---
title: "会话与历史"
description: "以完整文本轮次管理会话历史，通过 ConversationSupport.scoped(...) 统一构建期自动历史与请求构造，或用顶层 execute 编排多调用。"
weight: 40
---

![会话与历史架构](/images/architecture/conversation.svg)
{.architecture-light}

![会话与历史架构](/images/architecture/conversation-dark.svg)
{.architecture-dark}

<!-- ARCHITECTURE_LOGIC_START -->

## 逻辑流程与调用时序

近期窗口是完整历史的投影，不删除窗口外轮次。普通文本助手先定义 ConversationSupport.scoped(...)，构建期通过 apply(scoped.history()) 挂载自动历史；跨多次模型调用或非 Answer 编排保留显式 ConversationSupport.execute(...)。

### 逻辑流程：分支与校验点

~~~mermaid
flowchart TD
  K[带 tenant/subject/conversation/turnId 的 AgentRequest] --> R[Executor 内打开历史 Session]
  R --> P[近期问答前置到 Prompt]
  P --> M[事务外执行模型与工具]
  M --> D[Start / Delta 可先交付]
  D --> C{候选 Complete 生成且工具已排空？}
  C -->|否| E[失败或取消，不提交]
  C -->|是| T{答复非空且未被阻断？}
  T -->|否| O[完成清理并交付对应终态]
  T -->|是| A[按观察版本 CAS 追加问答]
  A -->|CAS 冲突| F[记录失败，不发成功 Complete]
  A -->|提交成功| O
~~~

### 调用时序：组件怎样交接

Executor 内部暂存候选 Complete，不缓存所有 Delta；只有受管工具排空、准备资源释放且历史提交成功后，才记录成功 Outcome 并交付 Complete。

~~~mermaid
sequenceDiagram
  autonumber
  participant A as 应用 / SSE
  participant C as AgentClient（已 apply scoped.history）
  participant X as AgentRequestExecutor
  participant H as HistoryStore
  participant M as ChatClient / 模型
  A->>C: answerStream(request)
  C->>X: 静态字段校验后启动受管执行
  X->>H: recent(key, 窗口大小)
  H-->>X: 历史与观察版本
  X->>M: 历史消息前置 + 当前请求
  M-->>X: Start / Delta
  X-->>A: 转发非终态事件
  M-->>X: 最终文本与候选 Complete
  Note over X: 持有候选 Complete，排空工具并释放准备资源
  alt 答复可保存且 CAS 成功
    X->>H: append(版本, turnId, 完整问答)
    H-->>X: 提交成功
    X-->>A: 记录终态并交付 Complete
  else 提交冲突、超时或上游失败
    X-->>A: 失败终态，不发成功 Complete
  end
~~~

答复为 BLOCKED、空白或被投影为不保存时，不执行 append。稳定 turnId 不是幂等重试许可：断线后先用 find(key, generation, turnId) 核对是否已提交；直接重复提交会触发 Conflict。多调用/非 Answer 场景使用 ConversationSupport.execute(...)。

<!-- ARCHITECTURE_LOGIC_END -->

## 主流程

1. **读取近期轮次**：按会话加载快照与预期版本，入口为 `ConversationHistoryStore`。
2. **构建期挂载或顶层编排**：普通文本助手先用 `var support = ConversationSupport.scoped(store, namespace, recentTurns)` 定义共享会话范围，构建期通过 `.apply(support.history())` 在执行器内自动读历史与提交，请求期用 `support.request(key, turnId, message)` 或 `support.requestBuilder(...)` 构造带归属信息的请求；多调用或非文本编排用 `ConversationSupport.execute(...)`。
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
| [ConversationHistoryStore](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-conversation/src/main/java/quick/start/boot/agentplatform/conversation/ConversationHistoryStore.java) | 完整轮次历史与版本契约 |
| [ConversationSupport](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-conversation/src/main/java/quick/start/boot/agentplatform/conversation/ConversationSupport.java) | `scoped(...)` 统一构建期自动历史与请求构造，以及 `execute(...)` 顶层多调用编排 |
| [JdbcConversationHistoryStore](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-conversation/src/main/java/quick/start/boot/agentplatform/conversation/JdbcConversationHistoryStore.java) | 基于 JDBC 的 CAS 版本追加与分页查询 |

## 继续阅读

- [持久会话与内存记忆](/docs/concepts/conversations/)
- [多轮与历史](/docs/scenarios/04-conversations-and-history/)
