---
title: "07 · 任务、审批与恢复"
description: "状态 CAS、人工确认、幂等操作与断连回放。"
weight: 70
---

本指南依据 `agent-platform-task-state` 以及仓库中的两个真实参考样例（`samples/legal-agent` 与 `samples/booking-agent` + `agent-platform-app` 中的 `BookingAssistantService`），说明如何接入持久化任务状态、字段补丁、人工审批与断连恢复。

## 1. Maven 依赖

~~~xml
<dependency>
  <groupId>org.dw</groupId>
  <artifactId>quick-start-boot-agent-task-state</artifactId>
  <version>0.2.0-SNAPSHOT</version>
</dependency>
<dependency>
  <groupId>org.dw</groupId>
  <artifactId>quick-start-boot-web</artifactId>
  <version>0.2.0-SNAPSHOT</version>
</dependency>
~~~

## 2. 两条已验证范式与真实接线

### 范式 A：标准流转与类型化补丁（见 `samples/legal-agent`）

1. **装配状态投影与 `directTool`**（见 [LegalCaseAgent.java](https://github.com/fire8862005/agent-platform/blob/main/samples/legal-agent/src/main/java/quick/start/boot/agentplatform/sample/legal/LegalCaseAgent.java#L88-L113) 与 [LegalCasePatchTool.java](https://github.com/fire8862005/agent-platform/blob/main/samples/legal-agent/src/main/java/quick/start/boot/agentplatform/sample/legal/LegalCasePatchTool.java#L32-L37)）：

~~~java
// LegalCaseAgent 构造函数中的真实接线：
taskAgent = TaskAgentSupport.of(dependencies.store(), LegalCaseAgent::project);
casePatches = taskAgent.statePatches(CaseContext.class, LegalCaseAgent::reviewObjective);
taskAgent.configure(client, new ContextBudgetAdvisor(new ContextBudget(8192, OUTPUT_TOKENS, 512),
        new TextPromptTokenEstimator(new JTokkitTokenCountEstimator())));
var patchTool = LegalCasePatchTool.create(casePatches);

// LegalCasePatchTool.create 内部调用 TaskStatePatchToolSupport.directTool(...)：
TaskStatePatchToolSupport.directTool(NAME,
        "Update only the current case objective; case identity, jurisdiction and facts are read-only.",
        SCHEMA, Patch.class, JSON, patches,
        new GuardedToolCallback.Limits(MAX_INPUT_CHARS, MAX_OUTPUT_CHARS));
~~~

2. **流式执行后原子提交待审批状态**（见 [LegalCaseTaskFlow.java](https://github.com/fire8862005/agent-platform/blob/main/samples/legal-agent/src/main/java/quick/start/boot/agentplatform/sample/legal/LegalCaseTaskFlow.java#L67-L75)）：使用 `TaskRunStreamSupport.resumeInput(...)`，暂存 `Complete`，待 `TaskRunStore` 持久化复核请求成功后再向客户端交付 `Complete` 与 `InteractionRequested`。

### 范式 B：证据提案补丁 + 断连工具排空 + 幂等外部操作（见 `samples/booking-agent` 与 `agent-platform-app`）

1. **需原文证据与澄清的字段提案**（见 [BookingPatchTool.java](https://github.com/fire8862005/agent-platform/blob/main/samples/booking-agent/src/main/java/quick/start/boot/agentplatform/sample/booking/BookingPatchTool.java#L32-L41)）：调用 `TaskStatePatchToolSupport.proposalTool(...)`，结合 `TaskStatePatchProposalValidator` 验证每个字段都有用户原话证据。
2. **断连后仍安全排空在途工具并写回状态**（见 [BookingAssistantService.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-app/src/main/java/quick/start/boot/agentplatform/demo/BookingAssistantService.java#L103-L126)）：

~~~java
var active = runs.submitInput(owner, interactionId);
long observedTaskVersion = taskState.load(owner).version();
var execution = agent.streamExecution(owner, conversationId, message);
var park = execution.toolsDrained()
    .then(Mono.fromCallable(() -> parkForInput(owner, active, observedTaskVersion))
        .subscribeOn(Schedulers.boundedElastic()))
    .cache();
return execution.events()
    .doOnNext(event -> executionId.set(event.executionId()))
    .doOnError(error -> recoverAfterDelivery(park))
    .concatWith(park.map(pending -> new AgentStreamEvent.InteractionRequested(...)))
    .doOnCancel(() -> recoverAfterDelivery(park));
~~~

3. **客户端重连事件游标回放**（见 [BookingAssistantController.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-app/src/main/java/quick/start/boot/agentplatform/demo/BookingAssistantController.java#L65-L72)）：通过 `TaskRunSseSupport.parseCursor(lastEventId, after)` 与 `TaskRunSseSupport.adapt(...)` 按游标回放持久化业务事件。
4. **人工审批后的受控外部写操作**（见 `TaskOperationExecutor` 与 [BookingRunDemo.java](https://github.com/fire8862005/agent-platform/blob/main/samples/booking-agent/src/main/java/quick/start/boot/agentplatform/sample/booking/BookingRunDemo.java)）：绑定任务版本与有效期、CAS 占位后调用外部接口；结果不确定时按 `operationKey` 查回执而不盲目重试。

## 3. 安全与边界清单

- `TaskKey(tenant, subject, taskId)` 必须由服务端经 `TaskOwnerResolver` + `TaskAccessAuthorizer` 校验后构造，严禁从模型参数读取。
- `TaskStateAdvisor` 在每轮模型调用前读取最新版本号写入 `TaskStateSlot`，工具更新时通过 CAS 拦截过期覆盖。
- 客户端重连必须遵循：**先查快照 → 按游标拉 `/events` → 用新 `interactionId` 提交**。

## 4. 当前代码能力边界与不足

- **不保证跨两个 Store 的原子事务**：`JdbcTaskStateStore` 与 `JdbcTaskRunStore` 各自做单表/单运行 CAS，框架不提供跨两套 Store 或跨外部系统的分布式事务。
- **无跨进程崩溃自动恢复**：`toolsDrained()` 仅限当前 JVM 内同步工具退出；若进程在 `RUNNING` 期间崩溃，重启后不会自动续跑模型，业务需自行决定开放输入、标记失败或人工核对。
- **两套流式恢复写法未统一**：`TaskRunStreamSupport` 仅覆盖 Legal 这类单次事件写回场景；像 Booking 这样同时产生两条领域事件且需断连排空的场景，仍需业务直接编排 `streamExecution` + `toolsDrained()`。
- **不提供通用两阶段审批工作流引擎**：审批状态机、驳回逻辑与补偿动作仍由应用在 `BookingRunFlow` / `LegalCaseTaskFlow` 中手工编写。

## 5. 本地验收与参考源码

本类成组验收：`python scripts/verify-scenarios.py 07`；环境、报告判定和全部场景入口见[全场景离线验收](/docs/reference/scenario-matrix/#全场景离线验收)。以下命令用于进一步定向排查。

~~~powershell
. .\scripts\use-jdk25.ps1
mvn -B -ntp -pl agent-platform-task-state,samples/legal-agent,samples/booking-agent -am verify
node --test agent-platform-app/src/test/js/booking-replay.test.cjs
~~~

- 参考实现：[LegalCaseAgent.java](https://github.com/fire8862005/agent-platform/blob/main/samples/legal-agent/src/main/java/quick/start/boot/agentplatform/sample/legal/LegalCaseAgent.java)、[LegalCaseTaskFlow.java](https://github.com/fire8862005/agent-platform/blob/main/samples/legal-agent/src/main/java/quick/start/boot/agentplatform/sample/legal/LegalCaseTaskFlow.java)、[BookingPatchTool.java](https://github.com/fire8862005/agent-platform/blob/main/samples/booking-agent/src/main/java/quick/start/boot/agentplatform/sample/booking/BookingPatchTool.java)、[BookingAssistantService.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-app/src/main/java/quick/start/boot/agentplatform/demo/BookingAssistantService.java)、[agent-platform-task-state/README.md](/docs/architecture/modules/task-state/)
