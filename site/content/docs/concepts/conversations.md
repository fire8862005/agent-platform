---
title: "会话与历史：怎样接着聊，也能查到旧记录"
linkTitle: "会话与历史"
description: "从客服的连续追问，理解近期记忆、完整历史、并发冲突和断线后的结果确认。"
weight: 30
---

用户问完“这件商品能退吗”，接着说“那运费呢”，助手需要知道上一轮在聊什么；用户下次打开页面，还可能要查看原来的问答。**前者需要把近期对话交给模型，后者需要保存完整历史，两件事可以一起做。**

## 保存了历史，模型就会记住吗

不会。模型只看得到本次请求实际带上的内容。即使数据库保存了一百轮，应用这次只读取最近六轮，模型通常也只看到这六轮和当前问题。

框架提供两条常用路线：

| 业务需要 | 选择 |
| --- | --- |
| 先实现当前会话里的连续追问 | `AgentConversations` 配合应用提供的 `ChatMemory` |
| 还要持久保存、分页查阅和检查并发更新 | `ConversationSupport` 配合 `ConversationHistoryStore` |

同一条问答路径选一种历史来源。把同一份历史再从另一套记忆组件注入，会让模型重复看到内容，也浪费输入空间。历史保留多久、每次读多少轮，由应用配置。

## 一轮问答怎样保存

以持久客服为例，一次完整处理如下：

1. 服务端确认当前用户有权访问这个会话，读取近期问答及会话版本。
2. 把历史和当前问题交给 Agent；需要政策资料时，再按当前权限检索。
3. 检查最终回答是否允许保存，例如不保存空答复或被证据策略阻断的结果。
4. 用读取时的版本提交这一整轮问题与答复，成功后交付完成结果。

模型生成期间不占着数据库事务。只有最后写入时开启短事务，这样长时间生成不会一直占用数据库连接。

近期历史按时间正序提供给模型；页面查阅完整历史则可以从新到旧分页。一次分页使用固定观测版本，避免翻页途中新增消息造成视图漂移。

## 两个窗口同时发问，会不会互相覆盖

框架提交时检查版本，相当于说“只有历史仍是我刚才看到的那一版，才接受这次追加”。如果另一个请求已经先提交，本次提交就会冲突，不会静默把基于旧历史的回答混进去。

应用随后重新读取历史，并决定提示冲突还是重新生成。重新生成会再次调用模型，不能把它当作无成本重试。

删除后重新创建的会话还会有新的 `generation`，可理解为会话的“这一代”。旧请求不能把结果写回同名的新会话；删除也需要明确代次。

## 边生成边显示，什么时候才算完成

SSE 是服务端持续向页面发送事件的方式。`delta` 是生成中的文字片段；在通过 `ConversationSupport.history(...)` 挂载自动历史的受管流中，成功的 `Complete` 要等上游正常结束、同步工具排空、最终结果检查和历史持久化全部在执行器内完成后才交付。**看到了文字，不等于这一轮已经保存成功。**

默认先发的片段也可能还没完成最终引用核验。如果业务要求用户只能看到核验后的正文，应先缓冲，再展示全文。已经发出的片段无法撤回。

断线恰好发生在提交时，不能凭“没收到完成事件”判断没保存。应用为每次发问分配稳定的 `turnId`，结合会话 `generation` 查询这一轮是否已经提交；已提交就读取结果，尚未确定则重查或提示用户。

同一 `turnId` 可以防重复提交，但不保证只调用一次模型，也不保证工具只执行一次。订票、扣款等动作应使用[独立任务与回执协议](/docs/scenarios/07-task-state-approval-recovery/)。

## 开发者从哪里接入

下面是已认证服务层的最小用法：在构建 `AgentClient` 时挂载 `ConversationSupport.history(...)`，普通文本同步与流式问答都会在同一执行器边界内自动读取近期历史并在提交后交付终态：

~~~java
var agent = factory.builder("support", chatClientBuilder)
    .apply(ConversationSupport.history(history, "support", 6))
    .build();

var key = new ConversationHistoryStore.Key(
        "support", tenantId, subjectId, conversationId);
history.create(key); // 创建会话时调用

// 每次发问使用稳定的 turnId
var request = AgentRequest.builder(question)
    .tenantId(tenantId)
    .subjectId(subjectId)
    .conversationId(conversationId)
    .turnId(turnId)
    .build();
var answer = agent.answer(request);
// 流式：agent.answerStream(request) 或 agent.streamExecution(request)
~~~

会话键中的租户和主体来自可信服务端身份；知道一个会话 ID 不代表有权读取它。JDBC 存储需要应用提供数据源、驱动和建表迁移。默认保存用户文本和选定答复，工具内部轨迹、审批进度与业务回执各自存储。

需要跨多次模型调用保存一轮或处理非 `Answer` 编排时，使用顶层 `new ConversationSupport(history, recentTurns).execute(...)`；此时内部 `AgentClient` 不再重复挂载 `ConversationSupport.history(...)`。完整 Bean、分页与裁剪接线见[多轮与历史场景](/docs/scenarios/04-conversations-and-history/)，可运行组合见[持久客服样例](/docs/samples/customer-support-agent/#持久多轮--rag--sse)。输入太长怎么处理，继续看[上下文与预算](/docs/concepts/context-management/)。
