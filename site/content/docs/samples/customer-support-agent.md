---
title: "客服 Agent 样例"
weight: 30
---

与 Booking 一样可独立运行；本例只做客服问答，不写订单、不发起退款。原有轻量入口使用内存会话，新增持久入口演示 JDBC + RAG + SSE。虽然 `web` 模块传递引入 `task-state`，这里不使用任务状态或审批语义。一个 `CustomerSupportAgent` 提供两个明确的业务入口：

| 入口 | 检索与回答行为 |
| --- | --- |
| `refundPolicy(key, question)` | 走原生 RAG Advisor，生成前查当前主体可见的退款政策；找不到就直接回资料不足，不调用模型。该入口不暴露工具。 |
| `troubleshoot(key, question)` | 只提供 `search_manual` 工具。模型可以不查；调用时只传关键词，结果作为工具消息进入下一次推理，仍受上下文预算约束。 |

两个入口共享 `AgentConversations` 和同一个只读知识库。切换入口仍可续聊。样例调用方传入 `AgentConversations.Key(tenant, subject, conversationId)`；业务应用应先认证并授权，再用服务端身份生成或校验会话键。知识库按租户、记录可见主体和资料类型过滤，不使用问题或工具参数中的身份来扩大范围。应用明确选择业务入口，不演示自动意图分类。

公开结果由 `answer` 和 `retrievedSources` 组成。来源只有 `id` 和 `title`，不返回内部证据、工具参数或原始结果。来源表示本轮返回的检索资料，不证明回答中的每条结论，也不是模型文本的脱敏器。内存会话不跨进程；生产应用自己决定持久化、记忆保留和权限变更后的历史处理，并用真实授权检索和模型测试替换样例夹具。

## 运行

在仓库根目录使用 JDK 25，无需 API Key、模型服务或数据库：

~~~powershell
mvn -B -ntp -pl samples/customer-support-agent -am test
mvn -B -ntp -pl samples/customer-support-agent -am install -DskipTests
mvn -B -ntp -f samples/customer-support-agent/pom.xml org.codehaus.mojo:exec-maven-plugin:3.5.0:java '-Dexec.mainClass=quick.start.boot.agentplatform.sample.customersupport.CustomerSupportDemo'
~~~

`CustomerSupportDemo` 使用确定性模型走真实 Advisor 和工具循环，打印两条 JSON：退款政策来源 `refund-shop`，排障手册来源 `router-shop`。它只验证接线，不用于评价真实模型的工具选择和回答质量。应用装配可参考 [CustomerSupportAgent](https://github.com/fire8862005/agent-platform/blob/main/samples/customer-support-agent/src/main/java/quick/start/boot/agentplatform/sample/customersupport/CustomerSupportAgent.java)；通用入口见[快速开始](/docs/start/quickstart/)。

## 持久多轮 + RAG + SSE

需要跨请求保存聊天时，使用 [PersistentSupportConversation](https://github.com/fire8862005/agent-platform/blob/main/samples/customer-support-agent/src/main/java/quick/start/boot/agentplatform/sample/customersupport/PersistentSupportConversation.java)：一条授权退款政策检索，经 `CitedQueryAugmenter` 编号、`CitationVerifier.project` 核验并选择公开来源，再提交到 `ConversationHistoryStore`。SSE 的成功 `complete` 在提交完成后发出，其 data 为与同步接口相同的 `Reply(answer, retrievedSources)`；`start`、`delta`、安全 `error` 继续使用默认协议。

这条路径只注入持久历史的最近两轮，不再叠加 `AgentConversations` 或 `MessageChatMemoryAdvisor`。原有两个轻量入口保持独立；不提供内存历史到 JDBC 的隐式迁移。应用按场景选其中一条接线。

完成上面的 reactor install 后，在仓库根目录运行：

~~~powershell
./scripts/run-pg-sample.ps1 -Sample support
~~~

[PersistentSupportDemo](https://github.com/fire8862005/agent-platform/blob/main/samples/customer-support-agent/src/main/java/quick/start/boot/agentplatform/sample/customersupport/PersistentSupportDemo.java) 不需要外部模型，使用公共 PostgreSQL 的 support_conversation schema。先按[统一数据库管理](/docs/reference/database/)准备 PG 与私有配置，再由 run-pg-sample.ps1 加载同一份连接。每次运行创建新会话，打印同步 JSON、start/delta/complete 及重建后的 persistedTurns: 2；已有数据不清空。该入口只验证确定性模型接线，不代表真实模型质量；它打印 SSE 帧，不启动 HTTP 服务。

应用接入时明确以下边界：

- `Key(namespace, tenant, subject, conversationId)` 来自认证后的服务层；样例资料检索绑定可信租户和主体，不能接受请求体中的身份自行扩大权限。样例内固定身份仅用于离线运行。
- 客户端为一次发问保存稳定 `turnId`，服务端授权后使用它；断连时先按会话代次和 `turnId` 查询已提交结果。版本冲突由应用决定重新生成，不自动重试模型或外部工具。
- 来源只公开 `id`、`title`，历史只保存选定的用户与回答文本。生产应用管理会话目录、历史授权、保留期限、删除与生产数据库迁移。资料权限收紧不会自动清除旧回答。
- 无可见资料、预算超限、引用无效、存储冲突会产生安全 `error`，不交付成功 `complete`。最终核验不能撤回已流出的 `delta`；要求严格预审时，应用需缓冲后再交付。
- 单路本地检索不另开 Advisor 线程池；切换到远程检索时需配置网络超时及应用管理的执行资源。

[PersistentSupportConversationTest](https://github.com/fire8862005/agent-platform/blob/main/samples/customer-support-agent/src/test/java/quick/start/boot/agentplatform/sample/customersupport/PersistentSupportConversationTest.java) 组合真实 JDBC、Advisor 和内存 HTTP 路由，覆盖历史追问、租户资料过滤、主体隔离、公开 SSE、提交顺序、非法引用、空授权召回、取消、并发提交冲突和历史 + 检索总预算。更多接线说明见[持久会话指南](/docs/concepts/conversations/)和 [RAG 分层指南](/docs/scenarios/05-rag-knowledge-qa/)。

两个实际 Demo 的入口输出由 [CustomerSupportDemoTest](https://github.com/fire8862005/agent-platform/blob/main/samples/customer-support-agent/src/test/java/quick/start/boot/agentplatform/sample/customersupport/CustomerSupportDemoTest.java) 一并回归，确保复用 factory 后原有内存与工具演示仍能运行。
