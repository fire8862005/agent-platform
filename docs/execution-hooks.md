# 执行生命周期与业务钩子指南

本文说明一次 Agent 同步或流式执行中，业务侧可以介入的全部生命周期钩子、真实代码实例、流式落库的阻塞与并发策略，以及当前已知边界与待增强项。整体架构与模块职责见[平台架构](architecture.md)，按业务场景选型见[场景快速上手总目录](scenarios/README.md)。

## 1. 一次执行的完整时序与 6 类业务钩子

平台在 `AgentClient` / `AgentRuntime` 的同步与流式入口共享同一套准备和生命周期契约（已由 [PreparationContractTest.java](../agent-platform-app/src/test/java/quick/start/boot/agentplatform/demo/PreparationContractTest.java#L52-L101) 验证 8 个入口执行顺序完全一致）：

~~~mermaid
flowchart LR
    A["onStart"] --> B["prepare (AgentRequestPreparer)"]
    B --> C["onPrepared"]
    C --> D["configure (Prompt / Advisors)"]
    D --> E["toolResolver 选工具"]
    E --> F["模型调用与 Spring AI 内部工具循环"]
    F --> G["onResult (结果交付前)"]
    G --> H{"终态分支"}
    H -->|正常| I["释放准备资源 -> onComplete"]
    H -->|失败或超时| J["onError"]
    H -->|取消或断连| K["onCancel"]
    I --> L["close (最多一次)"]
    J --> L
    K --> L
~~~

> 旁路观测通道 `ExecutionEventSink` 会与上述主流程并行收到按 `sequence` 递增的细粒度事件（`Started`、`Delta`、`ToolStarted`、`ToolCompleted`、`Completed`、`Failed`、`Cancelled`），其失败不会影响主执行结果。

| 业务介入时机 | 平台承接点 | 影响主结果 | 典型用途 |
| --- | --- | --- | --- |
| 执行前准备与资源托管 | `AgentRequest.builder(...).prepare(...)` + `AgentPreparationContext` | 是 | 动态加载上下文、创建本次执行独占的 MCP 连接或下游句柄并托管释放 |
| 单次请求完整生命周期 | `AgentExecutionLifecycle<T>` | 是 | 任务状态流转、强一致短事务落库、用量快照采集、独占资源兜底清理 |
| 模型循环内**每一轮**调用前 | Spring AI `Advisor`（经 `ChatClient` 或 `AgentRequest.configure(...)`） | 是 | 每轮工具回填后重算 Token 预算（`ContextBudgetAdvisor`）、刷新任务状态快照（`TaskAgentSupport`） |
| 单个工具调用前后 | `GuardedToolCallback` | 是 | 工具级入参/出参限长、基于 `ToolContext` 的鉴权、返回结果脱敏投影 |
| 过程中细粒度旁路监听 | `ExecutionEventSink` + `AgentExecutionEvent` | 否 | 审计日志、过程埋点、异步状态推送、工具调用耗时跟踪 |
| 流式落库与断连工具排空 | `TaskRunStreamSupport` / `AgentClient.streamExecution` | 是 | 暂存 `Complete` 等数据库事务提交成功后再交付；断连后等待在途同步工具退出再写回状态 |

---

## 2. 真实代码实例（严格对照仓库实现）

### 实例 1：请求级生命周期 `AgentExecutionLifecycle<AgentClient.Answer>`

适用于同步 `answer` 与流式 `answerStream`。`AgentExecutionLifecycle`（[AgentExecutionLifecycle.java](../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AgentExecutionLifecycle.java)）通过 `Supplier` 工厂按次创建，保证每次订阅拥有独立实例、所有回调串行执行（[AgentLifecycleScope.java](../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AgentLifecycleScope.java)）。

仓库真实示例见 [DemoAnswerLifecycle.java](../agent-platform-app/src/main/java/quick/start/boot/agentplatform/demo/DemoAnswerLifecycle.java)：

~~~java
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.springai.AgentExecutionLifecycle;
import quick.start.boot.agentplatform.springai.AgentRequestContext;

public final class DemoAnswerLifecycle implements AgentExecutionLifecycle<AgentClient.Answer> {

    private static final Logger log = LoggerFactory.getLogger(DemoAnswerLifecycle.class);

    private String executionId;

    @Override
    public void onStart(AgentRequestContext context) {
        executionId = context.executionId();
        log.info("demo.task.started executionId={}", executionId);
    }

    @Override
    public void onResult(AgentClient.Answer result) {
        // 在 Answer / Complete 交付给下游前执行；此处抛异常会阻断成功交付并转走 onError
        log.info("demo.task.result executionId={} evidenceStatus={}", executionId, result.evidenceStatus());
    }

    @Override
    public void onComplete() {
        log.info("demo.task.completed executionId={}", executionId);
    }

    @Override
    public void onError(Throwable error) {
        log.info("demo.task.failed executionId={} errorType={}", executionId, error.getClass().getName());
    }

    @Override
    public void onCancel() {
        log.info("demo.task.cancelled executionId={}", executionId);
    }

    @Override
    public void close() {
        log.info("demo.task.closed executionId={}", executionId);
    }

}
~~~

接入方式（同步或流式共用同一工厂参数）：

~~~java
var answer = agent.answer(request, DemoAnswerLifecycle::new);
var stream = agent.answerStream(request, DemoAnswerLifecycle::new);
~~~

> 区别提示：在 `answerStream(request, lifecycle)` 中，`onResult(Answer)` **仅在最终 `AgentStreamEvent.Complete` 交付前触发一次**（见 [AgentClient.java](../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AgentClient.java#L219-L223)），不会对每个中间 `Delta` 片段触发。

### 实例 2：流式逐片生命周期 `AgentExecutionLifecycle<ChatClientResponse>`

若需要监听原生流的每一个分片（例如记录供应商累计 token 用量快照），使用 `chatResponseStream(request, lifecycle)`。仓库真实示例见 [AgentUsageExample.java](../agent-platform-app/src/main/java/quick/start/boot/agentplatform/demo/AgentUsageExample.java#L37-L62)：

~~~java
import java.util.Optional;
import java.util.function.Consumer;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.metadata.EmptyUsage;
import quick.start.boot.agentplatform.springai.AgentExecutionLifecycle;
import quick.start.boot.agentplatform.springai.AgentRequestContext;

public static AgentExecutionLifecycle<ChatClientResponse> usageLifecycle(Consumer<AgentUsageExample.Report> report) {
    return new AgentExecutionLifecycle<>() {
        private String executionId;

        private AgentUsageExample.Counts latest;

        @Override
        public void onStart(AgentRequestContext context) {
            executionId = context.executionId();
        }

        @Override
        public void onResult(ChatClientResponse result) {
            var metadata = result.chatResponse().getMetadata();
            var usage = metadata == null ? null : metadata.getUsage();
            if (usage != null && !(usage instanceof EmptyUsage)) {
                latest = new AgentUsageExample.Counts(usage.getPromptTokens(), usage.getCompletionTokens(),
                        usage.getTotalTokens());
            }
        }

        @Override
        public void onComplete() {
            report.accept(new AgentUsageExample.Report(executionId, Optional.ofNullable(latest)));
        }
    };
}
~~~

### 实例 3：执行前准备与资源托管 `AgentRequest.prepare(...)`

在模型调用前组装系统/用户消息、注入当次执行的 `toolContext` 或托管需自动释放的连接资源（参考 [PreparationContractTest.java](../agent-platform-app/src/test/java/quick/start/boot/agentplatform/demo/PreparationContractTest.java#L71-L87) 与 [McpAgentTools.java](../agent-platform-mcp-client/src/main/java/quick/start/boot/agentplatform/mcp/client/McpAgentTools.java#L42-L64)）：

~~~java
import java.util.Map;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import quick.start.boot.agentplatform.springai.AgentPreparationResult;
import quick.start.boot.agentplatform.springai.AgentRequest;

var request = AgentRequest.builder("question")
    .agentId("agent")
    .prepare((input, context) -> {
        context.ensureActive();
        // 如申请了独占外部资源（例如 MCP Client），移交关闭所有权给当前执行：
        // context.register(createdClient);
        // 如需在异常或客户端断连时立即中止在途 I/O：
        // context.onTermination(cancelAction);
        return AgentPreparationResult.builder()
            .system(new SystemMessage("prepared system"))
            .user(new UserMessage("enhanced question"))
            .toolContext(Map.of("b", 3))
            .memoryConversationId("prepared-memory")
            .build();
    })
    .build();
~~~

- 通过 `context.register(AutoCloseable)` 托管的资源会在 `onComplete` 之前自动释放；释放失败时会转走 `onError`，不会误触发 `onComplete`。
- `context.onTermination(Runnable)` 仅在异常、超时或取消时触发，正常结束不会执行。

### 实例 4：旁路过程事件观测 `ExecutionEventSink`

[AgentAutoConfiguration.java](../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/config/AgentAutoConfiguration.java#L69-L79) 会自动装配容器中声明的 `ExecutionEventSink` Bean（未提供时默认 `ExecutionEventSink.NOOP`）。事件类型由密封接口 [AgentExecutionEvent.java](../agent-platform-core/src/main/java/quick/start/boot/agentplatform/core/AgentExecutionEvent.java) 定义：

~~~java
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import quick.start.boot.agentplatform.core.AgentExecutionEvent;
import quick.start.boot.agentplatform.core.ExecutionEventSink;

@Configuration(proxyBeanMethods = false)
public class ExecutionObservationConfiguration {

    @Bean
    ExecutionEventSink executionEventSink() {
        return event -> {
            switch (event) {
                case AgentExecutionEvent.Started started -> {
                    // started.context().executionId(), started.mode()
                }
                case AgentExecutionEvent.Delta delta -> {
                    // 仅包含通过流式策略后实际发布的片段
                }
                case AgentExecutionEvent.ToolStarted toolStarted -> {
                    // toolStarted.toolCallId(), toolStarted.toolName()
                }
                case AgentExecutionEvent.ToolCompleted toolCompleted -> {
                    // toolCompleted.toolName(), toolCompleted.status()
                }
                case AgentExecutionEvent.Completed completed -> {
                    // completed.blocked()
                }
                case AgentExecutionEvent.Failed failed -> {
                    // failed.errorType(), failed.timedOut()（不含原始异常消息与堆栈）
                }
                case AgentExecutionEvent.Cancelled cancelled -> {
                    // cancelled.sequence()
                }
            }
        };
    }

}
~~~

> 约定：同一执行内串行通知，不同执行间可能并发；实现应快速返回（例如写入异步队列），**通知失败不改变执行结果**，不得用于强一致业务状态落库。

### 实例 5：流式任务先落库再交付终态 vs 断连工具排空

- **范式 A（暂存 `Complete`，等 `TaskRunStore` CAS 写入成功后再发终态与待审批事件）**，见 [LegalCaseTaskFlow.java](../samples/legal-agent/src/main/java/quick/start/boot/agentplatform/sample/legal/LegalCaseTaskFlow.java#L67-L75) 与 [TaskRunStreamSupport.java](../agent-platform-task-state/src/main/java/quick/start/boot/agentplatform/state/TaskRunStreamSupport.java#L65-L89)：

~~~java
return streams.resumeInput(key, interactionId, observed -> materialsReceived(observed, materialsReference),
        "CASE_MATERIALS_RECEIVED", interactionId, started -> analysis.get(), (started, answer) -> {
            var reviewId = UUID.randomUUID().toString();
            return reviewRequested(started, reviewId, "确认案件分析后继续。", reviewId);
        });
~~~

- **范式 B（正常、异常、断连共享单次写回，等待在途同步工具全部退出后在弹性线程池执行 JDBC）**，见 [BookingAssistantService.java](../agent-platform-app/src/main/java/quick/start/boot/agentplatform/demo/BookingAssistantService.java#L108-L125)：

~~~java
var execution = agent.streamExecution(owner, conversationId, message);
var park = execution.toolsDrained()
    .then(Mono.fromCallable(() -> parkForInput(owner, active, observedTaskVersion))
        .subscribeOn(Schedulers.boundedElastic()))
    .cache();
return execution.events()
    .doOnNext(event -> executionId.set(event.executionId()))
    .doOnError(error -> recoverAfterDelivery(park))
    .concatWith(park.map(pending -> new AgentStreamEvent.InteractionRequested(
            executionId.get(), pending.id(), "CLARIFICATION", pending.prompt(), AgentContentFormat.PLAIN_TEXT)))
    .doOnCancel(() -> recoverAfterDelivery(park));
~~~

---

## 3. 流式落库会不会阻塞？串行还是并行策略怎么选？

### 3.1 区分“打字过程阻塞”与“服务器并发阻塞”

1. **不会阻塞流式打字过程**：在 `AgentExecutionLifecycle.onResult(Answer)` 和 `TaskRunStreamSupport` 中，模型输出的每个 `Delta` 都会实时推送给前端；只有末尾的 `Complete`（或随后的 `InteractionRequested`）会等待一次短事务落库完成。常规单行 JDBC 提交通常为毫秒级，用户几乎无感。
2. **不会卡死 Reactor 非阻塞调度线程**：
   - [AgentRequestExecutor.java](../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AgentRequestExecutor.java#L236-L261) 已通过 `publishOn(Schedulers.boundedElastic())` / `subscribeOn(Schedulers.boundedElastic())` 将 `AgentExecutionLifecycle` 的全部回调切换到弹性阻塞线程池执行；
   - [BookingAssistantService.java](../agent-platform-app/src/main/java/quick/start/boot/agentplatform/demo/BookingAssistantService.java#L110-L112) 的落库同样显式运行在 `Schedulers.boundedElastic()`。

### 3.2 串行还是并行落库：交由业务按一致性级别选择

平台不强制所有数据都串行落库，两种策略可在同一次请求中共存：

| 业务数据类别 | 推荐策略 | 对应接入方式 | 原因 |
| --- | --- | --- | --- |
| **强一致业务状态**（会话历史立即刷新可见、审批/待输入 `interactionId`、任务状态推进、额度扣减） | **串行短事务落库后再发 `Complete`** | `AgentExecutionLifecycle.onResult(Answer)`、`TaskRunStreamSupport` 或 `streamExecution` + `concatWith(park)` | 写入失败绝不能向前端交付成功终态；前端下一步动作强依赖新版本或新 `interactionId` |
| **最终一致旁路数据**（审计日志、统计埋点、异步消息通知、慢外部回调） | **异步并行（先给前端发完，后台入队/MQ 落库）** | `ExecutionEventSink`，或在 `AgentExecutionLifecycle.onComplete()` 中仅执行异步投递 | 避免慢下游或短暂抖动拖慢主回答或导致合法回答失败 |

---

## 4. 注意事项、当前边界与待增强项

### 业务接入必须遵守的 4 条边界

1. **绝不要把大模型调用包进数据库事务**：模型生成耗时以秒计，持有数据库连接会迅速耗尽连接池。正确模式是“先读库 -> 结束事务 -> 调模型 -> 开短事务用 `revision` CAS 写库”（参考 `PersistentConversation` 与 `JdbcMdsConversationStore`）。
2. **控制 `onResult` 耗时与连接池**：`AgentExecutionLifecycle.onResult` 计入本次执行的 `executionTimeout` 总期限，且运行在 `boundedElastic` 线程池，禁止在其中做慢第三方 HTTP 或重计算。
3. **不在 Controller 内手工 `.subscribe()` 或 `.blockLast()`**：流式接口直接返回 `Flux<ServerSentEvent<...>>` 给 Spring，由容器统一管理订阅和客户端断连取消信号。
4. **`TaskRunStreamSupport` 的首次认领线程**：`TaskRunStreamSupport.run(...)` 中的 `claim.get()` 在订阅线程上执行；在 Servlet（Spring MVC）容器下属可阻塞线程，若接入纯非阻塞 WebFlux 运行时，需确保在弹性线程池订阅或自行调度阻塞存储调用。

### 当前已知缺口（统一跟踪在 [TODO 文档](todo.md)）

- **`AgentClient.streamExecution(request)` 暂未提供 `AgentExecutionLifecycle` 重载**：[AgentClient.java](../agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AgentClient.java#L63-L65) 当前固定传入 `null`。若后续业务同时需要 `toolsDrained()` 与请求级生命周期回调，再补充对应重载。
- **`answerStream` 暂缺逐片 `Delta` 同步改写/内容审核钩子**：`answerStream` 的 `onResult` 仅针对最终聚合 `Answer`；若未来多个业务出现流式实时敏感词审核或逐片改写共性需求，再评估补充流式分片拦截扩展点（当前可通过 `chatResponseStream(request, lifecycle)` 或在返回 `Flux` 上组合操作符满足）。

---

## 5. 本地验收测试

~~~powershell
. .\scripts\use-jdk25.ps1
mvn -B -ntp -pl agent-platform-spring-ai -am -Dtest=ExecutionResourceContractTest,DiagnosticLoggingTest test
mvn -B -ntp -pl agent-platform-task-state -am -Dtest=TaskRunStreamSupportTest test
mvn -B -ntp -pl agent-platform-app -am -Dtest=PreparationContractTest,AgentLifecycleTest,ManagedAgentLifecycleTest,ExecutionContextEventsTest test
~~~
