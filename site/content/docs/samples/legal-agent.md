---
title: 法律助手：围绕一个案件持续分析
description: 从补充案件材料到人工审阅，理解案件状态、法规检索与对话之间的关系。
weight: 30
linkTitle: 法律助手
---

> 用户：这是一起租赁纠纷。我想先整理需要补充的材料，再看看相关规定。

这样的请求会持续很多轮：用户陆续补材料，工作目标可能改变，分析结果还需要人工审阅。助手既要理解最近的话，也要知道当前在处理哪个案件、已经保存了哪些事实、这次查到了哪些法规。

本样例提供 `LegalCaseAgent` 和 `LegalCaseTaskFlow` 两个服务组件，以及确定性测试。它没有专用 HTTP Controller；你可以先通过测试观察过程，再接入自己的案件系统。

## 先给案件一个独立的状态

想象用户已经聊了几十轮，最开始说的案件目标离开了模型的历史窗口。此时仅靠聊天记录，后续分析就可能丢失关键前提。因此，样例把案件信息保存成业务状态，每轮调用重新读取当前版本。

`CaseContext` 包含 `caseId`、`jurisdiction`、`matter` 和 `objective`，分别表示案件编号、法域、事项和工作目标。可以把它看成一份有版本的业务 DTO，由 `TaskStateStore` 保存，再通过 `TaskStateAdvisor` 投影到模型输入。

案件归属使用 `TaskKey(tenant, subject, taskId)`。这些值应由服务端认证和案件授权确定。聊天中说“帮我看看另一个案件”，不会自动取得那个案件的访问权。

**状态保存当前事实，历史帮助理解追问。** 两者配合，最近消息才可以安全地按窗口淘汰，而不必让模型从长对话中反复猜案件情况。

## 再把法规带进这一轮分析

用户问“还需要补哪些材料”时，应用先准备当前案件，再通过 `DocumentRetriever` 取得当前身份有权访问的法规片段。模型收到的输入同时包含案件状态和资料，但两种信息有不同来源。

~~~mermaid
flowchart TD
  C[案件状态与当前版本] --> P[本轮模型输入]
  H[最近对话] --> P
  R[授权检索的法规片段] --> P
  P --> A[分析文字与实际检索来源]
~~~

案件事实来自应用保存的状态和已校验材料，法规依据来自本轮检索，分析文字则是模型的生成结果。这个区分应一直保留到公开展示：有法规来源，意味着可以追溯这轮用过的资料；是否适用当前案件的法域、时间和事实，仍需核对。

应用通过 `Dependencies` 提供案件存储、检索器、来源映射和检索执行器。`RetrievalEvidenceQueryAugmenter` 把实际交给查询增强器的来源记录到本轮证据。模型调用使用固定的 `legal-case` 定义，通过 `AgentClient` 执行。

## 用测试走完第一轮 {#运行}

在仓库根目录使用 JDK 25：

~~~powershell
mvn -pl samples/legal-agent -am test
~~~

先看 [LegalCaseAgentTest](https://github.com/fire8862005/agent-platform/blob/main/samples/legal-agent/src/test/java/quick/start/boot/agentplatform/sample/legal/LegalCaseAgentTest.java)。测试准备案件和法规片段，再用预设 `ChatModel` 检查它们是否同时进入模型输入、实际来源是否进入 `AgentClient.Answer.evidence`。这条路径不需要外部模型；法规分析的质量需要接真实模型后单独验证。

装配好 `LegalCaseAgent` 后，应用服务可以同步调用，也可以订阅流：

~~~java
// owner 已绑定认证主体，并通过当前案件的访问授权。
var answer = agent.answer(owner, "请结合当前案件目标，说明还需要哪些材料。");
var events = agent.answerStream(owner, "conversation-001", "请分析新补充的材料。");
~~~

这里返回的回答包含内部证据。接入公开接口时，应选择允许展示的来源字段并映射错误，不能把内部执行结果直接全部输出。

## 用户改变目标时，只修改允许的字段

> 用户：先不讨论后续诉讼，把工作目标改为整理证据清单。

样例允许模型通过 `update_case_objective` 提议修改 `objective`。这个工具只开放工作目标，案件编号、法域和事项都不接受任意写入。

真正更新前，`reviewObjective` 会比较模型本轮看到的状态和数据库当前状态：目标缺失时要求澄清，空白时拒绝；如果另一个请求已把目标改成不同内容，返回冲突。若目标没有冲突，只是其他版本发生变化，业务才显式允许重基，并保留当前案件身份和事实。

这一步演示了模型提议与业务更新的衔接。工具可写哪些字段、何时允许重基，都由案件应用定义，框架负责版本与补丁执行机制。

## 材料到了以后，怎样等人审阅

`LegalCaseTaskFlow` 进一步保存流程进度。用户尚未提交材料时，任务停在等待输入；应用校验并保存材料引用后启动分析；分析完成后，先保存等待审阅状态，再交付完成事件和交互请求。

~~~text
等待材料 → 分析材料 → 等待人工审阅
                         ├─ 通过 → 完成
                         └─ 拒绝 → 取消
~~~

在等待材料状态下，材料已经由应用保存后，可以直接这样继续，无需再单独调用 `submitMaterials`：

~~~java
return flow.analyzeMaterials(owner, pendingInteractionId, materialsReference,
    () -> agent.answerStream(owner, message));
~~~

`pendingInteractionId` 用于核对这次答复是否对应当前等待。审阅通过或拒绝，也必须由授权入口提交，不能因为模型文字写着“已经批准”就跳过业务状态。

断开后可用 `eventsAfter` 读取已保存事件；它恢复的是交付进度，不会自动重新调用分析模型。应用决定恢复时机，并重新检查案件访问权。文件上传、材料检测和保存仍属于案件应用，流程组件只接受已经保存好的引用。

> [!DETAILS] 接正式案件系统前再看：检索和流程的边界
> 应用负责案件存储与访问授权、文档 ACL、法规版本、来源字段映射，以及法规现行有效性判断。样例不自动核验全部案件事实，也不构成法律意见。
>
> 教学测试可使用同步检索执行器。生产应注入受 Spring 管理、配置超时和并发上限的检索执行器。
>
> `TaskRunStore` 和 `TaskRunLifecycle` 保存等待状态及事件，`TaskRunStreamSupport` 处理 CAS、工具排空和持久化后的事件交付。`analyzeMaterials` 接收 `LegalCaseAgent.streamExecution`，与 Booking 复用同一受管收尾入口。分析中断时本例保留 `RUNNING` 供可信入口核对，成功后等待人工复核，批准后仍需显式完成。案件阶段、材料引用、审阅决定和恢复策略属于业务；本例没有外部材料提交或支付动作，因此不使用 `TaskOperationExecutor`。
>
> 固定测试资料 `src/test/resources/legal/civil-code-article-733.json` 根据全国人大法律法规数据库公开记录整理，保留原文链接、机关及日期，用于重复验证接线。运行时法规更新和适用性判断由接入应用负责。

## 回到代码，沿着这条案件线读

从测试中的案件和资料出发，进入 [LegalCaseAgent](https://github.com/fire8862005/agent-platform/blob/main/samples/legal-agent/src/main/java/quick/start/boot/agentplatform/sample/legal/LegalCaseAgent.java)，就能对应到状态投影、RAG 和目标更新三部分。目标补丁的参数边界在 [LegalCasePatchTool](https://github.com/fire8862005/agent-platform/blob/main/samples/legal-agent/src/main/java/quick/start/boot/agentplatform/sample/legal/LegalCasePatchTool.java)；材料和审阅的阶段变化在 [LegalCaseTaskFlow](https://github.com/fire8862005/agent-platform/blob/main/samples/legal-agent/src/main/java/quick/start/boot/agentplatform/sample/legal/LegalCaseTaskFlow.java)。

替换为自己的业务时，先接一个案件类型和少量可信法规，验证案件隔离、资料过滤和无来源时的反馈；再加入目标并发修改、错误交互 ID 和断线恢复。若你的需求只是一轮条款解释，可以先从[客服的资料问答](/docs/samples/customer-support-agent/)学起，等出现持续案件状态后再接任务组件。
