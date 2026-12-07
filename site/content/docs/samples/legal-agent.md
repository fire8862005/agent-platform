---
title: "法律 Agent：案件状态 + 法规 RAG"
weight: 40
---

本样例验证同一个 Agent Runtime 可以组合通用案件状态投影与法规检索证据。它使用 `TaskAgentSupport` 复用可信身份、逐轮状态上下文和统一 Advisor 接线，并通过 `RetrievalEvidenceQueryAugmenter` 把实际交给 Spring AI 查询增强器的资料来源写入本次回答证据。

法律问答没有提交外部副作用，因此不使用 `TaskOperationExecutor`，也不需要操作状态机。应用仍需提供案件状态存储、案件访问授权、法规检索器、文档 ACL、版本策略和来源字段映射。样例使用同步检索 executor 方便本地教学；生产环境应传入受 Spring 管理且配置了超时与并发上限的检索执行器。

`LegalCaseTaskFlow` 作为第二个可恢复交互样例，复用 `TaskRunStore` 和 `TaskRunLifecycle` 保存等待补充案件材料、等待人工审阅及事件游标；案件阶段、材料引用、审阅决定和恢复时机仍由法律应用定义。它与订票流程共享框架存储协议，但不共享 booking 的业务规则或副作用操作协议。

案件处于等待材料状态、应用已验证并保存材料后，直接用 `analyzeMaterials` 启动下一轮，不必先单独调用 `submitMaterials`：

```java
return flow.analyzeMaterials(owner, pendingInteractionId, materialsReference,
    () -> agent.answerStream(owner, message));
```

该入口核对本次答复与当前等待交互是否匹配；应用决定案件阶段和审阅提示，`TaskRunStreamSupport` 负责 CAS 和事件交付。只有审批等待已持久化，调用方才收到 `Complete` 和随后的 `InteractionRequested`。订阅断开后可以用 `eventsAfter` 读取已提交的事件，不会自动重跑 Agent。

在仓库根目录用 JDK 25 运行：

```powershell
mvn -pl samples/legal-agent -am test
```

`LegalCaseAgentTest` 使用确定性 `ChatModel` 验证案件状态和法规片段同时进入模型输入、来源进入 `AgentClient.Answer.evidence`。它验证接线与来源追踪，不评估真实模型的法律推理质量，也不构成法律意见。

测试文档 `src/test/resources/legal/civil-code-article-733.json` 根据全国人大法律法规数据库的公开记录整理，保留记录 ID、原文链接、制定机关、公布日期和施行日期。对该条文原句的数据库全文检索命中《中华人民共和国民法典》记录。固定样本用于重复验证接线；运行时检索、法规更新和现行有效性判断仍由接入应用负责。
