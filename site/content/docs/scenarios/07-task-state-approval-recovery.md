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

1. **装配状态投影与 `directTool`**（见 [LegalCaseAgent.java](https://github.com/fire8862005/agent-platform/blob/main/samples/legal-agent/src/main/java/quick/start/boot/agentplatform/sample/legal/LegalCaseAgent.java#L84-L107) 与 [LegalCasePatchTool.java](https://github.com/fire8862005/agent-platform/blob/main/samples/legal-agent/src/main/java/quick/start/boot/agentplatform/sample/legal/LegalCasePatchTool.java#L32-L37)）：

~~~java
// LegalCaseAgent 构造函数中的真实接线：
taskAgent = TaskAgentSupport.of(dependencies.store(), LegalCaseAgent::project);
casePatches = taskAgent.statePatches(CaseContext.class, LegalCaseAgent::reviewObjective);
var budget = ContextBudgetAdvisor.textTokens(8192, OUTPUT_TOKENS, 512);
var patchTool = LegalCasePatchTool.create(casePatches);
this.client = new AgentClientFactory(executor, properties)
    .builder(AGENT_ID, Objects.requireNonNull(model, "model"))
    .system("你是法律信息助手。区分案件材料与法规资料；引用不足时说明不确定，不把检索结果当作法律意见。")
    .options(ToolCallingChatOptions.builder().maxTokens(OUTPUT_TOKENS))
    .advisors(MessageChatMemoryAdvisor.builder(Objects.requireNonNull(memory, "memory")).build(), retrieval)
    .context(budget, taskAgent.stateSource())
    .toolResolver(ignored -> List.of(patchTool))
    .build();

// LegalCasePatchTool.create 内部调用 TaskStatePatchToolSupport.directTool(...)：
TaskStatePatchToolSupport.directTool(NAME,
        "Update only the current case objective; case identity, jurisdiction and facts are read-only.",
        SCHEMA, Patch.class, JSON, patches,
        new GuardedToolCallback.Limits(MAX_INPUT_CHARS, MAX_OUTPUT_CHARS));
~~~

2. **流式执行后原子提交待审批状态**（见 [LegalCaseTaskFlow.java](https://github.com/fire8862005/agent-platform/blob/main/samples/legal-agent/src/main/java/quick/start/boot/agentplatform/sample/legal/LegalCaseTaskFlow.java)）：`analyzeMaterials(...)` 使用统一的 `resumeInput(...)` 接入 `LegalCaseAgent.streamExecution(...)`，暂存 `Complete`，待同步工具排空且复核请求持久化成功后，再交付 `Complete` 与 `InteractionRequested`。中断时保留运行供可信入口核对，审批后的显式完成步骤仍由领域流程控制。

### 范式 B：证据提案补丁 + 断连工具排空 + 幂等外部操作（见 `samples/booking-agent` 与 `agent-platform-app`）

1. **需原文证据与澄清的字段提案**（见 [BookingPatchTool.java](https://github.com/fire8862005/agent-platform/blob/main/samples/booking-agent/src/main/java/quick/start/boot/agentplatform/sample/booking/BookingPatchTool.java#L32-L41)）：调用 `TaskStatePatchToolSupport.proposalTool(...)`，结合 `TaskStatePatchProposalValidator` 验证每个字段都有用户原话证据。
2. **断连后仍安全排空在途工具并写回状态**（见 [BookingAssistantService.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-app/src/main/java/quick/start/boot/agentplatform/demo/BookingAssistantService.java)）：与 Legal 共用 `TaskRunStreamSupport.resumeInput`。服务读取本轮业务状态版本并生成 Agent 执行，纯 `BookingRunFlow.parkForInput(...)` 返回下一步状态和事件批次；框架统一处理成功、错误与取消时的排空和提交，无需业务手写后台订阅或缓存收尾结果。

~~~java
// 公共入口形状；各回调只提供业务数据或创建本次执行。
streams.resumeInput(key, interactionId, nextState, eventType, eventPayload,
        claimed -> TaskRunStreamSupport.ManagedExecution.from(agentExecution.get()),
        completionDecision, terminationPolicy);
~~~

3. **客户端重连事件游标回放**（见 [BookingAssistantController.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-app/src/main/java/quick/start/boot/agentplatform/demo/BookingAssistantController.java#L65-L72)）：通过 `TaskRunSseSupport.parseCursor(lastEventId, after)` 与 `TaskRunSseSupport.adapt(...)` 按游标回放持久化业务事件。
4. **人工审批后的受控外部写操作**（见 `TaskOperationExecutor` 与 [BookingRunDemo.java](https://github.com/fire8862005/agent-platform/blob/main/samples/booking-agent/src/main/java/quick/start/boot/agentplatform/sample/booking/BookingRunDemo.java)）：绑定任务版本与有效期、CAS 占位后调用外部接口；结果不确定时按 `operationKey` 查回执而不盲目重试。

## 3. 安全与边界清单

- `TaskKey(tenant, subject, taskId)` 必须由服务端经 `TaskOwnerResolver` + `TaskAccessAuthorizer` 校验后构造，严禁从模型参数读取。
- `TaskStateAdvisor` 在每轮模型调用前读取最新版本号写入 `TaskStateSlot`，工具更新时通过 CAS 拦截过期覆盖。
- 客户端重连必须遵循：**先查快照 → 按游标拉 `/events` → 用新 `interactionId` 提交**。

## 4. 框架与业务的职责

| 能力 | 框架负责 | 业务负责 |
| --- | --- | --- |
| 状态与事件 | 一次 CAS、同事务写入有序事件批次、整批幂等、连续游标 | 领域状态 DTO、事件含义与安全载荷 |
| 流式执行 | 订阅时认领、协议校验、工具排空、持久化后交付终态、取消清理 | 创建 Agent 执行、成功/中断的纯状态决定 |
| 运行租约 | 流式认领与自动续租、到期查询、token 与版本校验、拒绝旧执行者写回 | 装配实例 ID 与租约时长、可信恢复入口及处置选择 |
| 审批与外部操作 | 待处理交互校验、版本约束、operationKey 与回执协议 | 审批权限、通过/驳回语义、补偿和下游客户端 |

Booking 的 `TASK_STATE_UPDATED` 和 `INPUT_REQUESTED` 现在随同一次等待状态迁移原子提交，两条事件共享一个结果版本。Legal 和 Booking 共用受管流式收尾，统一接收执行事件与工具排空信号。框架不需要知道机票、案件或审批结论。

### 运行租约与中断处置

~~~java
var store = new JdbcTaskRunStore<>(jdbc, objectMapper, RunState.class);
var streams = new TaskRunStreamSupport<>(store, instanceId, Duration.ofSeconds(30));
// 后续 stream / resumeInput 自动认领与续租。
// 可信管理入口核对后，选择停放而不是自动续跑模型：
streams.recoverExpired(key, observed -> new TaskRunStreamSupport.Update<>(
        TaskRunStatus.WAITING_FOR_INPUT, observed.state(),
        TaskRunInteraction.input(newInteractionId, "请核对上次处理结果后继续。"),
        List.of(new TaskRunEventData(recoveryEventId, "RUN_INTERRUPTED", "manual-review"))));
~~~

`expiredRuns(tenant, subject, limit)` 用于发现指定主体下过期运行；扫描结果只是候选，恢复仍需 CAS 检查。`recoverExpired` 不启动模型，且不允许直接认定完成；活跃租约、旧 token、并发恢复失败都拒绝写入。业务不用维护每条流的续租定时器；是否做全局扫描、何时通知管理人员由应用运维入口组织。

仍然保留的边界：

- `JdbcTaskRunStore` 的运行行与事件批次在同一事务；`JdbcTaskStateStore` 和它之间没有通用跨 Store 原子事务，更没有跨外部系统的分布式事务。
- `toolsDrained()` 只等待当前 JVM 内已进入的同步工具；租约不能撤销远端副作用。进程崩溃后不会自动续跑模型，下游结果未知时先查回执。
- 租约只约束 TaskRun 提交；独立 TaskStateStore 与外部写接口仍需自己的 CAS、幂等和权限。
- 框架不提供通用审批工作流引擎；审批阶段、驳回和补偿是业务的领域规则，复用通用并发与提交原语即可。

数据库直接使用 `task-state-schema.sql` 初始化当前结构，包含租约列与索引。本地 Booking 流式执行使用租约，初始化不重开已有运行；可信应用核对后显式调用 `recoverInterrupted`。更详细的协议与限制见[任务状态模块](/docs/architecture/modules/task-state/#统一流式收尾与运行租约)。

## 5. 本地验收与参考源码

本类成组验收：`python scripts/verify-scenarios.py 07`；环境、报告判定和全部场景入口见[全场景离线验收](/docs/reference/scenario-matrix/#全场景离线验收)。以下命令用于进一步定向排查。

~~~powershell
. .\scripts\use-jdk25.ps1
mvn -B -ntp -pl agent-platform-task-state,samples/legal-agent,samples/booking-agent -am verify
node --test agent-platform-app/src/test/js/booking-replay.test.cjs
~~~

- 参考实现：[LegalCaseAgent.java](https://github.com/fire8862005/agent-platform/blob/main/samples/legal-agent/src/main/java/quick/start/boot/agentplatform/sample/legal/LegalCaseAgent.java)、[LegalCaseTaskFlow.java](https://github.com/fire8862005/agent-platform/blob/main/samples/legal-agent/src/main/java/quick/start/boot/agentplatform/sample/legal/LegalCaseTaskFlow.java)、[BookingPatchTool.java](https://github.com/fire8862005/agent-platform/blob/main/samples/booking-agent/src/main/java/quick/start/boot/agentplatform/sample/booking/BookingPatchTool.java)、[BookingAssistantService.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-app/src/main/java/quick/start/boot/agentplatform/demo/BookingAssistantService.java)、[agent-platform-task-state/README.md](/docs/architecture/modules/task-state/)
