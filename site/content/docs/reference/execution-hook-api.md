---
title: "执行扩展 API 与接线"
description: "生命周期回调、请求准备、过程事件和受管流式提交的代码参考。"
weight: 34
---

先读[什么时候介入一次执行](/docs/concepts/execution-hooks/)，确定需要结果检查、旁路记录还是任务提交，再选择下面的 API。示例中的用量和日志类型来自所链接的仓库样例，不是可直接粘贴的独立应用。

## 生命周期与准备代码

### 实例 1：请求级生命周期 `AgentExecutionLifecycle<AgentClient.Answer>`

适用于同步 `answer` 与流式 `answerStream`。`AgentExecutionLifecycle`（[AgentExecutionLifecycle.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AgentExecutionLifecycle.java)）通过 `Supplier` 工厂按次创建，保证每次订阅拥有独立实例、所有回调串行执行（[AgentLifecycleScope.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AgentLifecycleScope.java)）。

仓库真实示例见 [DemoAnswerLifecycle.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-app/src/main/java/quick/start/boot/agentplatform/demo/DemoAnswerLifecycle.java)：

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

> 区别提示：在 `answerStream(request, lifecycle)` 中，`onResult(Answer)` **仅在最终 `AgentStreamEvent.Complete` 交付前触发一次**（见 [AgentClient.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AgentClient.java#L219-L223)），不会对每个中间 `Delta` 片段触发。

### 实例 2：流式逐片生命周期 `AgentExecutionLifecycle<ChatClientResponse>`

若需要监听原生流的每一个分片（例如记录供应商累计 token 用量快照），使用 `chatResponseStream(request, lifecycle)`。仓库真实示例见 [AgentUsageExample.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-app/src/main/java/quick/start/boot/agentplatform/demo/AgentUsageExample.java#L37-L62)：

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

在模型调用前组装系统/用户消息、注入当次执行的 `toolContext` 或托管需自动释放的连接资源（参考 [PreparationContractTest.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-app/src/test/java/quick/start/boot/agentplatform/demo/PreparationContractTest.java#L71-L87) 与 [McpAgentTools.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-mcp-client/src/main/java/quick/start/boot/agentplatform/mcp/client/McpAgentTools.java#L42-L64)）：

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

[AgentAutoConfiguration.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/config/AgentAutoConfiguration.java#L69-L79) 会自动装配容器中声明的 `ExecutionEventSink` Bean（未提供时默认 `ExecutionEventSink.NOOP`）。事件类型由密封接口 [AgentExecutionEvent.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-core/src/main/java/quick/start/boot/agentplatform/core/AgentExecutionEvent.java) 定义：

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

### 实例 5：统一流式任务收尾

Legal 与 Booking 使用同一个 `TaskRunStreamSupport` 入口，订阅时取得运行租约，转发增量、暂存 `Complete`，在工具退出且状态与事件批次提交后交付终态。成功和中断策略只返回业务决定。

~~~java
var streams = new TaskRunStreamSupport<>(runs, instanceId, Duration.ofSeconds(30));
return streams.resumeInput(key, interactionId, nextState, eventType, eventPayload,
        claimed -> TaskRunStreamSupport.ManagedExecution.from(agent.streamExecution(request)),
        completionDecision, terminationPolicy);
~~~

Legal 成功后请求人工复核，中断时保留 `RUNNING` 供可信入口核对；Booking 成功或中断后计算等待输入决定，业务状态变化和输入请求可随一次迁移提交两条有序事件。错误与取消都会等待同步工具退出，取消清理中的 JDBC 在弹性线程池执行。

参见 [LegalCaseTaskFlow.java](https://github.com/fire8862005/agent-platform/blob/main/samples/legal-agent/src/main/java/quick/start/boot/agentplatform/sample/legal/LegalCaseTaskFlow.java)、[BookingAssistantService.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-app/src/main/java/quick/start/boot/agentplatform/demo/BookingAssistantService.java) 和[任务状态模块](/docs/architecture/modules/task-state/#统一流式收尾与运行租约)。

---

## 提交与旁路通知的调度

### 增量交付与回调线程

1. **最终提交不要求先缓冲全部增量**：`answerStream` 可先向客户端转发 `Delta`（已发出的增量无法撤回），同时由 Executor 持有候选 `Complete`，在正常终结阶段依次完成工具排空、`prepareCompletion`、可选自动历史提交、`AgentExecutionLifecycle.onComplete()` / `close()`、资源完成与成功观测后再交付 `Complete`（同步 `answer` 也等同一终结阶段完成后返回）。普通文本自动历史推荐通过 `ConversationSupport.scoped(...).history()` 在构建期挂载，高级多调用或非文本编排继续使用 `ConversationSupport.execute` / `request`；因为自动历史先于 `onComplete` / `close` 提交，提交成功后若 `onComplete` 或 `close` 失败，调用方不会收到成功 `Complete`，但本轮历史可能已保存，需按 `find` 对账。`TaskRunStreamSupport` 继续负责任务运行状态与事件批次的外层提交；原生响应流（`chatResponseStream`）逐片触发 `onResult` 并交付，不等同于文本 `Complete`。提交耗时取决于数据库、连接池、锁等待和业务回调，应配置执行期限并实测。
2. **阻塞回调的调度位置**：
   - [ManagedExecutionPipeline.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/ManagedExecutionPipeline.java) 与 [AgentRequestExecutor.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AgentRequestExecutor.java) 通过 `publishOn(Schedulers.boundedElastic())` / `subscribeOn(Schedulers.boundedElastic())` 将 `AgentExecutionLifecycle` 的全部回调切换到弹性阻塞线程池执行，并由同一绝对 `executionTimeout` 边界覆盖启动、结果、资源释放与完成阶段；
   - [BookingAssistantService.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-app/src/main/java/quick/start/boot/agentplatform/demo/BookingAssistantService.java#L110-L112) 的落库同样显式运行在 `Schedulers.boundedElastic()`。

### 哪些写入必须先完成

平台不强制所有数据都串行落库，两种策略可在同一次请求中共存：

| 业务数据类别 | 推荐策略 | 对应接入方式 | 原因 |
| --- | --- | --- | --- |
| **会话与任务状态**（历史、审批/待输入 `interactionId`、任务进度） | **短事务提交后再交付成功终态** | 构建期 `ConversationSupport.scoped(...).history()`（自动文本历史）、`ConversationSupport.execute`（高级多调用或非文本编排）、`TaskRunStreamSupport`（任务状态与事件外层提交）；仅需拦截回答时可用 `onResult` | 受管文本执行会在工具排空、准备资源释放与历史提交后再交付 `Complete`（历史已提交后若 `onComplete`/`close` 失败需按 `find` 对账）；任务组件继续在工具退出后提交运行状态与事件批次，避免前端看到未提交的版本或输入标识 |
| **最终一致旁路数据**（审计日志、统计埋点、异步消息通知、慢外部回调） | **回调快速入队，后台消费落库** | `ExecutionEventSink`，或在 `AgentExecutionLifecycle.onComplete()` 中仅执行异步投递；队列及投递策略由应用提供 | Sink 是同步通知且吞掉通知异常；生命周期回调抛异常仍会影响执行，不提供通知持久性或恰好一次保证 |

---

## 接入边界

### 业务接入必须遵守的 4 条边界

1. **绝不要把大模型调用包进数据库事务**：模型生成耗时以秒计，持有数据库连接会迅速耗尽连接池。正确模式是“先读库 -> 结束事务 -> 调模型 -> 开短事务用 `revision` CAS 写库”（参考 `PersistentConversation` 与 `JdbcMdsConversationStore`）。
2. **控制 `onResult` 耗时与连接池**：`AgentExecutionLifecycle.onResult` 计入本次执行的 `executionTimeout` 总期限，且运行在 `boundedElastic` 线程池，禁止在其中做慢第三方 HTTP 或重计算。
3. **不在 Controller 内手工 `.subscribe()` 或 `.blockLast()`**：流式接口直接返回 `Flux<ServerSentEvent<...>>` 给 Spring，由容器统一管理订阅和客户端断连取消信号。
4. **`TaskRunStreamSupport` 的首次认领线程**：`TaskRunStreamSupport.runManaged(...)` 中的 `claim.get()` 在订阅线程上执行；在 Servlet（Spring MVC）容器下属可阻塞线程，若接入纯非阻塞 WebFlux 运行时，需确保在弹性线程池订阅或自行调度阻塞存储调用。

### 当前已知缺口（统一跟踪在 [TODO 文档](https://github.com/fire8862005/agent-platform/blob/main/docs/todo.md)）

- **`AgentClient.streamExecution(request)` 暂未提供 `AgentExecutionLifecycle` 重载**：[AgentClient.java](https://github.com/fire8862005/agent-platform/blob/main/agent-platform-spring-ai/src/main/java/quick/start/boot/agentplatform/springai/AgentClient.java#L63-L65) 当前固定传入 `null`。若后续业务同时需要 `toolsDrained()` 与请求级生命周期回调，再补充对应重载。
- **`answerStream` 暂缺逐片 `Delta` 同步改写/内容审核钩子**：`answerStream` 的 `onResult` 仅针对最终聚合 `Answer`；若未来多个业务出现流式实时敏感词审核或逐片改写共性需求，再评估补充流式分片拦截扩展点（当前可通过 `chatResponseStream(request, lifecycle)` 或在返回 `Flux` 上组合操作符满足）。

---

## 本地验收

~~~powershell
. .\scripts\use-jdk25.ps1
mvn -B -ntp -pl agent-platform-spring-ai -am -Dtest=ExecutionResourceContractTest,DiagnosticLoggingTest test
mvn -B -ntp -pl agent-platform-task-state -am -Dtest=TaskRunStreamSupportTest test
mvn -B -ntp -pl agent-platform-app -am -Dtest=PreparationContractTest,AgentLifecycleTest,ManagedAgentLifecycleTest,ExecutionContextEventsTest test
~~~
