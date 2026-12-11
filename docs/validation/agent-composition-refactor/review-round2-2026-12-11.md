# Agent 组合重构二次实施审核（2026-12-11）

依据：[spec](../../session/2026-12-11-agent-composition-spec.md) 7.3–7.4 与第 12 节；前次记录：[F1–F3](review-2026-12-11.md)；当前状态：[验收总表](README.md)。

历史记录：本轮 F2/F4 已修复，原未通过结论、探针基线与修复证据保留在下文；不代表后续全部审核结论。当前 F1–F6 均 RESOLVED，以[验收总表](README.md)及[独立复核](review-recheck-2026-12-12.md)为准。

## F2：失败回调自身阻塞仍会卡住超时交付（P1 / RESOLVED）

位置：[ManagedExecutionPipeline.java](../../../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/ManagedExecutionPipeline.java)；[AgentLifecycleScope.java](../../../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AgentLifecycleScope.java)。

原缺陷：首轮修复虽在锁被占用时仅登记 pending，但锁空闲时 `tryLock()` 成功，`drainLocked()` 仍在错误传播线程同步执行 `onError` 和 `close`，导致 `Flux.never()` 超时后阻塞的 `onError` 或失败路径 `close` 卡住错误交付。

原独立复现：模型流使用 `Flux.never()`，不阻塞 `onStart`；`executionTimeout=200ms`。分别令生命周期 `onError`、失败路径 `close` 使用不响应中断的 latch 阻塞。确认回调已进入后再等待 700ms，下游仍未收到错误；释放 latch 后才收到。两种情形指标均已为 `TIMED_OUT`。

修复实现：
- `AgentLifecycleScope` 新增 `failAsync(Throwable error, AtomicBoolean delivered)`，与 `cancelAsync()` 一致地登记唯一 `PendingTermination` 并调度至 `Schedulers.boundedElastic()` 执行 `drainIfUncontended()`；绝不在错误传播或计时器线程同步执行用户 `onError` / `close`。
- `ManagedExecutionPipeline` 在任意超时路径（`executionTimeout`、`streamIdleTimeout`、父期限、`scope` 期限）先同步锁定唯一 `Outcome = TIMED_OUT`、`context.end()` 与 `delivered.set(true)`，再异步调度 `abortAsync(...)` 与 `lifecycle.failAsync(...)`，使调用方无需等待阻塞回调即可收到 `AgentExecutionException(TimeoutException)`；释放 latch 后回调严格串行且各至多执行一次，`Outcome` 始终只有 `TIMED_OUT`。
- 同步对齐 [AgentLifecycleTest.java](../../../agent-platform-app/src/test/java/quick/start/boot/agentplatform/demo/AgentLifecycleTest.java) 中 3 个超时测试用 `CountDownLatch` 等待异步收尾完成（与同文件取消测试一致，未放宽任何断言）。

红灯与复验记录：
- 新增测试（[FailureTerminationGovernanceTest.java](../../../agent-platform-spring-ai/src/test/java/quick/start/boot/agentplatform/springai/FailureTerminationGovernanceTest.java)）：
  - `timeoutDeliversErrorWhileOnErrorOrFailureCloseBlocksWithFreeLock`（参数化覆盖 5 入口 `ANSWER_SYNC` / `ANSWER_STREAM` / `ENTITY` / `CHAT_RESPONSE` / `CHAT_RESPONSE_STREAM` × `ON_ERROR` / `FAILURE_CLOSE`，共 10 组合：修复前 10/10 红灯超时；修复后在释放 latch 前即收到 `AgentExecutionException(TimeoutException)`，无成功结果/无历史写入，释放后 `errorCount == 1`、`closeCount == 1`、`outcomes == [TIMED_OUT]`）。
- 同探针重跑：
  - `PROBE timeoutOnError: errorDeliveredWhileCallbackBlocked=true, outcomes=[TIMED_OUT]`
  - `PROBE timeoutFailureClose: errorDeliveredWhileCallbackBlocked=true, outcomes=[TIMED_OUT]`

## F4：普通异常进入同步清理后可以无限越过执行期限（P1 / RESOLVED）

位置：[ManagedExecutionPipeline.java](../../../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/ManagedExecutionPipeline.java)；[AgentLifecycleScope.java](../../../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AgentLifecycleScope.java)；[AgentRequestContext.java](../../../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AgentRequestContext.java)。

原缺陷：`attachTermination` 中的 `onErrorMap` 位于 `applyDeadlines` 下游。普通模型/转换/业务异常先终止 `timeout` 计时器，随后在无期限保护的 `handleFailure` 内同步执行 `context.abort(unwrapped)` 和 `lifecycle.fail`，且 `execution.failed` 写在 `abort` 之后，导致清理阻塞期间调用方无限等待且 `outcomes=[]`。

原独立复现：`chatResponse` 使用立即抛 `IllegalStateException` 的模型；`prepare` 登记一个用 latch 阻塞的 `onTermination` 通知；`executionTimeout=200ms`。进入异常清理后等待 700ms，同步调用仍未结束且 `outcomes=[]`。释放清理后才抛错，`outcomes=[FAILED]`。

修复实现（统一治理边界，消除错误前提）：
- 将普通业务异常的失败收尾移入 `applyDeadlines` **内部**（`body.apply(run).onErrorResume(handleInnerFailure)`），使 `executionTimeout`、父期限与 `scope` 期限同时覆盖正常执行体与失败清理阶段：
  1. `handleInnerFailure` 捕获非取消/非超时业务异常后，**立即**记录 `terminalFailure`、锁定唯一 `execution.failed(...)`（`Outcome = FAILED`，不再出现阻塞期间 `outcomes=[]`）并调用 `context.end()` 封闭新工作与历史提交入口。
  2. 随后在 `Schedulers.boundedElastic()` 上运行受期限约束的 `context.abort(unwrapped, delivered)` 与 `lifecycle.fail(wrapped, delivered)`。若在期限内完成，主异常携带全部 `suppressed` 清理错误并直接交付。
  3. 若准备资源 `close()`、`onTermination` 或生命周期 `onError`/`close` 阻塞超过期限，`applyDeadlines` 触发后由 `handleOuterFailure` 立即置 `delivered.set(true)`、保持主业务异常 `primary` 与唯一 `Outcome = FAILED` 不翻转、将 `TimeoutException` 记为 `primary` 的 suppressed、异步补齐尚未启动的 `abortAsync` / `lifecycle.failAsync` 并立即交付给调用方。
  4. `AgentRequestContext.abort(primary, delivered)` 与 `AgentLifecycleScope.recordFailureDiagnostic(...)` 在 `delivered == false` 时将清理错误挂为 `suppressed`，在 `delivered == true`（超期后迟到抛错）时通过 `log.warn` / `log.debug` 记录带 `executionId` 与 `errorType` 的安全诊断（`agent.preparation.cleanup.failed`、`agent.lifecycle.error.failed`、`agent.lifecycle.close.failed`），既不丢诊断也不泄露原始异常消息或并发修改已交付异常。

红灯与复验记录：
- 新增测试（[FailureTerminationGovernanceTest.java](../../../agent-platform-spring-ai/src/test/java/quick/start/boot/agentplatform/springai/FailureTerminationGovernanceTest.java)）：
  - `businessFailureCleanupRespectsExecutionTimeoutAcrossEntrypoints`（参数化覆盖 5 入口 `ANSWER_SYNC` / `ANSWER_STREAM` / `ENTITY` / `CHAT_RESPONSE` / `CHAT_RESPONSE_STREAM` × 4 阻塞清理钩子 `RESOURCE_CLOSE` / `ON_TERMINATION` / `ON_ERROR` / `FAILURE_CLOSE`，共 20 组合：修复前 20/20 红灯超时；修复后释放 latch 前即受控抛主业务异常且 suppressed 含 `TimeoutException`、`outcomes == [FAILED]`，释放后确认所有清理/回调各至多执行一次、无历史写入、无成功交付、`outcomes` 保持 `[FAILED]`）。
  - `lateCleanupAndLifecycleCloseFailuresAfterDeadlineDeliveryLogSafeDiagnostics`（验证超期交付后迟到的 `onTermination` 与 `lifecycle.close` 异常记录安全诊断事件且不泄露敏感详情：修复前红灯，修复后绿灯）。
- 同探针重跑：
  - `PROBE businessFailureCleanup: errorDeliveredWhileCleanupBlocked=true, outcomes=[FAILED]`
  - `PROBE businessFailureCleanupAfterRelease: outcomes=[FAILED]`

## 本轮修复后复验命令与证据汇总

1. **红灯阶段证据（修复代码前）**：
   - `. .\scripts\use-jdk25.ps1; mvn -B -ntp -pl agent-platform-spring-ai -am test "-Dtest=FailureTerminationGovernanceTest" "-Dsurefire.failIfNoSpecifiedTests=false"` → `Tests run: 31, Failures: 0, Errors: 31, Skipped: 0`（31/31 全红，精确复现重开 F2 与新增 F4）。
2. **定向治理回归与双探针重跑**：
   - `. .\scripts\use-jdk25.ps1; mvn -B -ntp -pl agent-platform-spring-ai,agent-platform-conversation,samples/customer-support-agent,agent-platform-app -am test "-Dtest=FailureTerminationGovernanceTest,ExecutionGovernanceTimeoutTest,ExecutionResourceContractTest,AgentAnswerHistoryTest,ConversationSupportTest,AgentLifecycleTest,ManagedAgentLifecycleTest,PreparationGovernanceTest,AgentTimeoutPolicyTest,AgentObservabilityTest,ExecutionContextEventsTest,StreamLifecycleTest,PersistentSupportConversationTest,AgentExecutionScopeTest" "-Dsurefire.failIfNoSpecifiedTests=false"` → 12 模块全部 `BUILD SUCCESS`（exit 0）。
   - `python -X utf8 target/agent-composition-review/run_probe.py` 与 `python -X utf8 target/agent-composition-review/run_failure_probe.py` → 7/7 观察全部满足预期（exit 0）。
3. **代码质量与变异（G6）**：
   - `crapper --use-existing-coverage --threshold 10`（`ManagedExecutionPipeline.java` + `AgentLifecycleScope.java`）：exit `0`，最高 CRAP **7.2 < 10.0**（`AgentRequestContext.abort` 为 **6.0**，覆盖率 100.0%）。
   - `dryer --threshold 0.80`（`ManagedExecutionPipeline.java`、`AgentLifecycleScope.java`、`AgentRequestContext.java`）：exit `0`，`No duplicate candidates found.`。
   - `mutator --use-existing-coverage --max-workers 4`（`ManagedExecutionPipeline.java` + `AgentLifecycleScope.java`）：**`68 / 68` KILLED（100.0%，0 survived，0 uncovered，exit 0）**。
4. **全量串行回归（G5）**：
   - 九类场景：`. .\scripts\use-jdk25.ps1; python scripts/verify-scenarios.py` → exit `0`，9 场景全绿，`unique_tests=786`（报告：`target/scenario-validation/20261211-214300-cdf990fe/result.json`）。
   - 全 19 模块：`. .\scripts\use-jdk25.ps1; mvn -B -ntp verify` → exit `0`，`BUILD SUCCESS`（`Tests run: 2601, Failures: 0, Errors: 0, Skipped: 21`，`spring-javaformat:validate` 全通过）。
5. **文档与 UTF-8 编码（G7）**：
   - `render_architecture.py --check`、`check_docs.py`、`hugo --gc --minify`、`check_site.py`、`git diff --check`、`encoding_guard.py --check-question-runs` 全通过（exit 0）。

## 历史二次审核基线留存（修复前观察）

修复前二次独立审核执行的定向命令（13 个测试类 125 用例全绿但未覆盖锁空闲失败回调与普通异常清理期限）与探针观察保留如下：

    . ./scripts/use-jdk25.ps1
    mvn -B -ntp -pl agent-platform-spring-ai,agent-platform-conversation,samples/customer-support-agent,agent-platform-app -am test "-Dtest=ExecutionGovernanceTimeoutTest,ExecutionResourceContractTest,AgentAnswerHistoryTest,ConversationSupportTest,AgentLifecycleTest,ManagedAgentLifecycleTest,PreparationGovernanceTest,AgentTimeoutPolicyTest,AgentObservabilityTest,ExecutionContextEventsTest,StreamLifecycleTest,PersistentSupportConversationTest,AgentAutoConfigurationTest" "-Dsurefire.failIfNoSpecifiedTests=false"

修复前独立探针（`python -X utf8 target/agent-composition-review/run_failure_probe.py`）观察：

    PROBE timeoutOnError: errorDeliveredWhileCallbackBlocked=false, outcomes=[TIMED_OUT]
    PROBE timeoutFailureClose: errorDeliveredWhileCallbackBlocked=false, outcomes=[TIMED_OUT]
    PROBE businessFailureCleanup: errorDeliveredWhileCleanupBlocked=false, outcomes=[]
    PROBE businessFailureCleanupAfterRelease: outcomes=[FAILED]

修复后同探针复跑观察：

    PROBE timeoutOnError: errorDeliveredWhileCallbackBlocked=true, outcomes=[TIMED_OUT]
    PROBE timeoutFailureClose: errorDeliveredWhileCallbackBlocked=true, outcomes=[TIMED_OUT]
    PROBE businessFailureCleanup: errorDeliveredWhileCleanupBlocked=true, outcomes=[FAILED]
    PROBE businessFailureCleanupAfterRelease: outcomes=[FAILED]
