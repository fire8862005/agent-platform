---
title: 客服助手：从退款问题到资料问答
description: 跟着一位用户的退款与排障问题，理解 RAG、工具调用，以及跨请求保存会话的方法。
weight: 20
linkTitle: 客服助手
---

> 用户：商品签收十天了，还能退吗？

这句话很短，但回答不能只凭常识。客服需要知道适用哪一份政策、政策如何计算退货时限，以及用户有没有补充其他条件。这个样例从这里开始：让一个普通 Java 服务先取得资料，再请模型把规则解释清楚。

仓库提供了可运行的离线 Demo，也提供使用 PostgreSQL 的持久会话 Demo。它们演示客服服务层，不启动客服网站；正式应用的 Controller、登录和订单系统仍由你接入。

## 先让政策成为回答的依据

在 Spring Boot 中，你可能会写一个 Service 查询政策，然后返回 DTO。这里保留这一步，只在取到政策之后增加一次模型调用：把用户的问题、最近对话和可见政策放在一起，请模型解释。

调用入口是 `refundPolicy(key, question)`。其中 `key` 标识租户、用户和会话；检索器根据这个可信上下文过滤资料。当前租户公开的政策和明确允许该主体访问的资料，才有机会进入模型输入。

~~~mermaid
flowchart TD
  Q[用户询问退货条件] --> R[按当前身份检索政策]
  R --> C{有可见政策吗}
  C -->|有| M[问题与政策一起交给模型]
  C -->|无| N[直接说明资料不足]
  M --> A[返回解释和本轮来源]
~~~

这就是本例的 **RAG（检索增强生成）**：先取资料，再根据资料生成。业务侧通过 `AgentRag.augmented(...)`（轻量客服）或 `AgentRag.grounded(...)`（持久客服）一行挂载授权检索与来源记录，框架底层继续复用 Spring AI 的 `RetrievalAugmentationAdvisor`。

这里有一个有意固定的顺序：每次解释退款政策都先检索，查不到就返回“没有找到当前权限范围内的退款政策”，不调用模型。这比在提示词里写“回答之前记得查政策”更明确，因为顺序由代码保证。

轻量 Demo 的资料放在 `SupportKnowledge` 内存集合里。先用几条清楚的政策看懂流程即可；向量数据库是后续可选的检索实现。

## 跑一次，看看返回了什么 {#运行}

在仓库根目录使用 JDK 25，执行下面的命令。这个 Demo 不需要 API Key、外部模型或数据库。

~~~powershell
mvn -B -ntp -pl samples/customer-support-agent -am test
mvn -B -ntp -pl samples/customer-support-agent -am install -DskipTests
mvn -B -ntp -f samples/customer-support-agent/pom.xml org.codehaus.mojo:exec-maven-plugin:3.5.0:java '-Dexec.mainClass=quick.start.boot.agentplatform.sample.customersupport.CustomerSupportDemo'
~~~

程序打印两条 JSON：退款政策的来源包含 `refund-shop`，排障手册的来源包含 `router-shop`。先关注两个公开字段：`answer` 是回答，`retrievedSources` 是本轮实际返回过的资料来源，每项只包含 `id` 和 `title`。

Demo 里的模型按预设响应执行，相当于给调用链安排了一个稳定的测试返回值。它能证明资料和工具正确接上了，真实模型是否会正确选择工具、理解政策例外，需要另做问题集验证。

## 用户换了问题，检索方式也可以变化

> 用户：先不问退货了。我的路由器电源灯不亮，该查哪里？

这次不一定需要立即检索全部手册。应用选择 `troubleshoot(key, question)`，只向模型提供 `search_manual` 工具。模型可以先提出检查问题，也可以申请搜索手册；调用时只提交关键词 `query`。工具再从执行上下文取得真实身份，查找当前用户可见的手册，把片段作为工具结果交回下一轮推理。

与退款入口相比，区别在于**谁决定什么时候查资料**。退款入口由应用固定检索，排障入口交给模型按需选择。两者都要过滤权限、限制上下文；排障入口也不保证模型每次都查手册。

这两个方法由应用明确选择，样例没有实现自动意图分类。把它们接入自己的 Controller 时，可以先用不同路由或页面入口区分，等业务规则稳定后再考虑自然语言分派。

## 同一位用户怎样接着聊

在已完成认证和会话授权的服务层，可以这样调用已装配的 `CustomerSupportAgent`：

~~~java
var key = new AgentConversations.Key("shop", "bob", "conversation-001");
var policy = support.refundPolicy(key, "签收后多久可以退货？");
var followUp = support.refundPolicy(key, "如果已经签收十天呢？");
var help = support.troubleshoot(key, "路由器的电源灯不亮。");
~~~

两个入口都用 `.apply(conversations.memory())` 接入同一个 `AgentConversations`，每轮用 `conversations.request(key, question)` 发问。切换入口仍可续聊，历史帮助模型理解“十天”指什么；本轮政策仍按当前身份重新检索。

示例中的固定身份仅用于教学。正式接口应从服务端认证结果生成租户和主体，再核对会话归属。用户自己在请求里填入 `tenant` 或 `subject`，不构成授权。

来源也有明确含义：它说明这轮交付过什么资料，便于追溯。它不能证明模型正确解释了每条政策，也不会替你过滤回答中可能出现的敏感文本。

## 重启后还要续聊时 {#持久多轮--rag--sse}

内存窗口适合学习和短期运行。需要跨请求、跨进程保留已完成问答时，使用 [PersistentSupportConversation](https://github.com/fire8862005/agent-platform/blob/main/samples/customer-support-agent/src/main/java/quick/start/boot/agentplatform/sample/customersupport/PersistentSupportConversation.java)。它读取持久历史的最近两轮，检索授权政策，编号来源，核验引用，最后把完整轮次提交到 `ConversationHistoryStore`。

持久客服用 `ConversationSupport.scoped(history, NAMESPACE, 2)` 指定历史范围，构建时通过 `.apply(conversations.history())` 接入自动读写，每轮用 `conversations.request(key, turnId, question)` 发问。不再叠加轻量记忆，避免同一段历史进入上下文两次。

按[数据库指南](/docs/reference/database/)准备公共 PostgreSQL 和私有连接配置，完成上面的 reactor install 后运行：

~~~powershell
./scripts/run-pg-sample.ps1 -Sample support
~~~

[PersistentSupportDemo](https://github.com/fire8862005/agent-platform/blob/main/samples/customer-support-agent/src/main/java/quick/start/boot/agentplatform/sample/customersupport/PersistentSupportDemo.java) 会创建新会话，打印同步 JSON、`start/delta/complete` 事件，以及重建后的 `persistedTurns: 2`。它使用预设模型、保留已有数据，只打印 SSE 帧，不启动 HTTP 服务。

`sse.adaptAnswer(events, PersistentSupportConversation::publicReply)` 只替换成功 `complete` 的内容。它要等引用核验和历史提交完成，返回与同步接口相同的 `Reply(answer, retrievedSources)`。`delta` 仍是生成中的片段；要求所有文字都经过预审才展示时，应用需要先缓冲或过滤增量，因为最终核验无法撤回已经发出的片段。

> [!DETAILS] 接入持久会话时再看：断连、并发与失败
> 客户端为一次发问保存稳定的 `turnId`；断连后先按会话代次和该 ID 查询已提交结果。版本冲突由应用决定是否重新生成，不自动重试模型或外部工具。
>
> 无可见资料、预算超限、引用无效或存储冲突时，返回安全 `error`，不交付成功 `complete`。`AgentRag.grounded(...)` 要求回答包含有效引用。`CitationVerifier.referencedSources(answer)` 按首次引用顺序选出来源，样例的 `publicReply` 只公开 `id` 和 `title`。历史只保存选定的问答文本。
>
> 应用负责会话目录、历史授权、保留期限、删除与数据库迁移。资料权限收紧不会自动清除过去已经保存的回答；内存历史也不会隐式迁移到 JDBC。
>
> 单路本地检索不另开 Advisor 线程池。改为远程检索时，应配置网络超时及应用管理的执行资源。

## 把样例换成自己的客服

先打开 [CustomerSupportDemo](https://github.com/fire8862005/agent-platform/blob/main/samples/customer-support-agent/src/main/java/quick/start/boot/agentplatform/sample/customersupport/CustomerSupportDemo.java) 看两次调用，再进入 [CustomerSupportAgent](https://github.com/fire8862005/agent-platform/blob/main/samples/customer-support-agent/src/main/java/quick/start/boot/agentplatform/sample/customersupport/CustomerSupportAgent.java) 的两个定义，最后读 [SupportKnowledge](https://github.com/fire8862005/agent-platform/blob/main/samples/customer-support-agent/src/main/java/quick/start/boot/agentplatform/sample/customersupport/SupportKnowledge.java) 的资料过滤。按这个顺序，先看到结果，再追到接线和数据，较容易把代码与前面的业务过程对应起来。

第一次替换，建议只接一类已发布政策：把演示集合换成有授权过滤的检索器，保留“没有资料就不生成”的规则，再换成真实模型。用政策例外、同义问法、无资料和跨租户问题检查结果。`CustomerSupportAgentTest` 覆盖轻量接线，`PersistentSupportConversationTest` 覆盖 JDBC、引用、隔离、取消与提交冲突，`CustomerSupportDemoTest` 回归两个实际 Demo。

当需求变成“替我退款”时，下一步是订单资格、人工确认、幂等和回执恢复。可以继续读[订票助手](/docs/samples/booking-agent/)，再用自己的退款规则实现相同的业务约束。会话与检索的通用接线分别见[持久会话](/docs/concepts/conversations/)和[RAG 场景](/docs/scenarios/05-rag-knowledge-qa/)。
