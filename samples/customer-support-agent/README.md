# 客服 Agent 样例

与 Booking 一样可独立运行；本例只做客服问答，不写订单、不发起退款，也不依赖 `task-state`。一个 `CustomerSupportAgent` 提供两个明确的业务入口：

| 入口 | 检索与回答行为 |
| --- | --- |
| `refundPolicy(key, question)` | 走原生 RAG Advisor，生成前查当前主体可见的退款政策；找不到就直接回资料不足，不调用模型。该入口不暴露工具。 |
| `troubleshoot(key, question)` | 只提供 `search_manual` 工具。模型可以不查；调用时只传关键词，结果作为工具消息进入下一次推理，仍受上下文预算约束。 |

两个入口共享 `AgentConversations` 和同一个只读知识库。切换入口仍可续聊。样例调用方传入 `AgentConversations.Key(tenant, subject, conversationId)`；业务应用应先认证并授权，再用服务端身份生成或校验会话键。知识库按租户、记录可见主体和资料类型过滤，不使用问题或工具参数中的身份来扩大范围。应用明确选择业务入口，不演示自动意图分类。

公开结果由 `answer` 和 `retrievedSources` 组成。来源只有 `id` 和 `title`，不返回内部证据、工具参数或原始结果。来源表示本轮返回的检索资料，不证明回答中的每条结论，也不是模型文本的脱敏器。内存会话不跨进程；生产应用自己决定持久化、记忆保留和权限变更后的历史处理，并用真实授权检索和模型测试替换样例夹具。

## 运行

在仓库根目录使用 JDK 21+，无需 API Key、模型服务或数据库：

~~~powershell
mvn -B -ntp -pl samples/customer-support-agent -am test
mvn -B -ntp -pl samples/customer-support-agent -am install -DskipTests
mvn -B -ntp -f samples/customer-support-agent/pom.xml org.codehaus.mojo:exec-maven-plugin:3.5.0:java '-Dexec.mainClass=quick.start.boot.agentplatform.sample.customersupport.CustomerSupportDemo'
~~~

`CustomerSupportDemo` 使用确定性模型走真实 Advisor 和工具循环，打印两条 JSON：退款政策来源 `refund-shop`，排障手册来源 `router-shop`。它只验证接线，不用于评价真实模型的工具选择和回答质量。应用装配可参考 [CustomerSupportAgent](src/main/java/quick/start/boot/agentplatform/sample/customersupport/CustomerSupportAgent.java)；通用入口见[快速开始](../../docs/api-quickstart.md)。
