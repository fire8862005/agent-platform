---
title: "会话与历史"
description: "普通多轮、完整轮次持久化与并发提交边界。"
weight: 30
---

需要同时支持多轮追问、历史分页和完整问答提交时，可接入 `org.dw:quick-start-boot-agent-conversation:0.2.0-SNAPSHOT`。使用 JDBC 实现时，再引入 Spring Boot JDBC starter 或应用已有的 `spring-jdbc` 和数据库驱动。通过应用的迁移工具创建会话表，并验证目标数据库。仓库离线回归使用测试作用域 H2；现有持久化运行样例的公共 PostgreSQL 连接与 schema 见[数据库管理](/docs/reference/database/)。[会话表参考 SQL](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-conversation/src/main/resources/agent-conversation-schema.sql)

## 在认证后的服务层接入

应用先解析可信的租户和主体，校验访问会话的权限，再组合应用命名空间与会话 ID。以下示例用一个 Bean 负责存储、另一个 Bean 负责每次执行的历史窗口与提交。

~~~java
@Bean
ConversationHistoryStore conversationHistoryStore(DataSource dataSource) {
    return new JdbcConversationHistoryStore(dataSource);
}

@Bean
ConversationSupport conversationSupport(ConversationHistoryStore history) {
    return new ConversationSupport(history, 6);
}
~~~

~~~java
// 创建会话的服务入口
var key = new ConversationHistoryStore.Key("support", tenantId, subjectId, conversationId);
history.create(key);

// 发送一轮问答的服务入口
var answer = conversations.answer(key, turnId, question, agentClient::answer);
// SSE 使用 conversations.answerStream(key, turnId, question, agentClient::answerStream)
~~~

`turnId` 是每次发问分配的稳定 UUID。文本便捷入口默认保留非空且未被证据策略阻断的答复。若需要自定义持久化规则、传入额外的 Agent 请求参数或调用不同的编排服务，同步使用 `ConversationSupport.execute`。它将会话快照交给应用，调用方可用 `ConversationSupport.request` 构造带历史消息的请求，再设置 Agent ID 或请求预处理。返回 `Optional.empty()` 可跳过某类结果的存储。流式入口也有接收请求 Builder 和最终结果投影的重载。

## 读取、裁剪和故障处理

- `recent(key, limit)` 一次读取版本与按时间正序排列的近期轮次。给同一问答路径选一种历史来源，避免与 `MessageChatMemoryAdvisor` 重复注入相同内容。按模型配置预算时，原文、历史和检索内容一起纳入最终输入检查。[裁剪接入示例](/docs/scenarios/04-conversations-and-history/#超预算时确定性裁剪旧轮次)
- `history(key, version, before, limit)` 用同一个 `Version` 读完一次分页。第一页传 `Optional.empty()`，后续页传上一页最小的轮次号。分页结果按轮次号降序排列，并限定在该观测版本以内。
- 模型执行放在数据库事务外。新增轮次必须匹配读取的会话代次和版本，冲突时重新读取历史并由调用方决定是否启动新一轮。流式允许先交付增量，成功的 `Complete` 在正常结束并完成持久化之后交付。若断连恰好发生在提交期间，用同一会话代次和 `turnId` 查找是否已经提交。
- 持久化内容限于应用传入的用户文本及选定的回复文本。按应用规则执行保留和删除。需删除整个会话时，显式传入其代次，数据库联动删除轮次。资料原文、工具内部轨迹、审批进度和外部回执应由各自的业务存储管理。[任务状态和恢复](/docs/scenarios/07-task-state-approval-recovery/)

## 组合场景：持久历史 + 授权 RAG + SSE

可直接运行[客服样例](/docs/samples/customer-support-agent/#持久多轮--rag--sse)，完整服务接线见 [PersistentSupportConversation.java](https://github.com/fire8862005/agent-platform/blob/main/samples/customer-support-agent/src/main/java/quick/start/boot/agentplatform/sample/customersupport/PersistentSupportConversation.java)。它复用 `ConversationSupport.execute` / `answerStream`：请求注入近期历史，RAG 使用可信身份检索，最终投影调用 `CitationVerifier.project` 校验引用，存储成功后才交付流式 `Complete`。业务不必复制来源筛选和编号排序代码。

浏览器在发送请求前保存该次发问的 `turnId`，从已授权的会话接口取得并保留 `generation`。断连后服务端先调用 `history.find(key, generation, turnId)` 查询；已提交则读取该轮次，未提交或提交状态尚未确定时按应用策略重查或提示用户重新生成。同一 `turnId` 防重复提交不等于不重复调用模型，不可把 HTTP 重试当成模型或外部工具的“恰好一次”。

该样例的 SSE `complete` data 只包含公开 `Reply`；默认 `delta` 是尚未完成最终引用核验的文本。若不能展示未经核验的正文，须在应用层缓冲再返回。普通聊天历史仍不承载任务审批进度或工具副作用恢复。
