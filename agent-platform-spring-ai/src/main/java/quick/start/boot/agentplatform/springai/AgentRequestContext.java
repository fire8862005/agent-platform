package quick.start.boot.agentplatform.springai;

import quick.start.boot.agentplatform.core.EvidenceTrace;
import quick.start.boot.agentplatform.core.EvidenceRecord;
import quick.start.boot.agentplatform.core.AgentExecutionEvent;
import quick.start.boot.agentplatform.core.ExecutionContext;
import quick.start.boot.agentplatform.core.ExecutionMetadata;
import quick.start.boot.agentplatform.core.ExecutionEventSink;
import tools.jackson.databind.ObjectMapper;
import io.micrometer.observation.Observation;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import org.springframework.ai.chat.client.ChatClientResponse;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import java.util.concurrent.TimeUnit;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.model.tool.ToolCallingChatOptions;

/** 一次执行的增强能力；不创建或改写原生请求，也不解释业务上下文。 */
public final class AgentRequestContext {

    /** 文本入口提供给原生 Advisor 的本次执行上下文；不写入模型消息。 */
    public static final String ADVISOR_CONTEXT_KEY = AgentRequestContext.class.getName();

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(AgentRequestContext.class);

    private final String executionId;

    private final ExecutionContext executionContext;

    private final ExecutionEventPublisher events;

    private final EvidenceTrace trace = new EvidenceTrace();

    private final AgentToolResolver resolver;

    private final ObjectMapper json;

    private final ToolResultPolicy toolResultPolicy;

    private final Observation observation;

    private final AgentExecution execution;

    private volatile boolean blocked;

    private volatile boolean streamBlocked;

    private volatile AgentClient.Answer answerOverride;

    private AgentRequestContext parent;

    private AgentExecutionScope scope;

    private ManagedToolCalls tools = new ManagedToolCalls();

    private AgentExecutionLimits limits = AgentExecutionLimits.DEFAULT;

    private long deadline = Long.MAX_VALUE;

    private final AtomicInteger toolCalls = new AtomicInteger();

    private final AtomicInteger childCalls = new AtomicInteger();

    private final AtomicBoolean ended = new AtomicBoolean();

    private final Sinks.Empty<Void> termination = Sinks.empty();

    private final Set<String> delegationTargets = ConcurrentHashMap.newKeySet();

    private AgentChildInvoker childInvoker;

    private final AgentPreparationContext preparation = new AgentPreparationContext(this);

    private java.util.function.Consumer<AgentPreparationResult> prepared = ignored -> {
    };

    AgentPreparationContext preparation() {
        return preparation;
    }

    void prepared(AgentPreparationResult result) {
        prepared.accept(result);
    }

    void onPrepared(java.util.function.Consumer<AgentPreparationResult> callback) {
        prepared = callback;
    }

    void abort(Throwable primary) {
        abort(primary, null);
    }

    void abort(Throwable primary, AtomicBoolean delivered) {
        end();
        try {
            preparation.end(true);
        }
        catch (RuntimeException | Error error) {
            if (primary != null && primary != error && (delivered == null || !delivered.get())) {
                ExecutionFailures.suppress(primary, error);
            }
            else {
                log.warn("Agent 准备阶段的资源清理失败：{}。", ExecutionDiagnostics.typeName(error));
                log.debug("agent.preparation.cleanup.failed executionId={} errorType={} diagnostics={}", executionId,
                        error.getClass().getName(), ExecutionDiagnostics.describe(error));
            }
        }
    }

    void completeResources() {
        preparation.end(false);
    }

    void govern(AgentRequestContext parent, Duration duration, AgentExecutionLimits limits) {
        govern(parent, duration, limits, null);
    }

    void govern(AgentRequestContext parent, Duration duration, AgentExecutionLimits limits, AgentExecutionScope scope) {
        govern(parent, duration, limits, scope, null);
    }

    void govern(AgentRequestContext parent, Duration duration, AgentExecutionLimits limits, AgentExecutionScope scope,
            ManagedToolCalls tools) {
        this.parent = parent;
        this.scope = parent == null ? scope : parent.scope;
        if (parent != null) {
            this.tools = parent.tools;
        }
        else if (tools != null) {
            this.tools = tools;
        }
        this.limits = limits;
        long localDeadline = System.nanoTime() + duration.toNanos();
        this.deadline = parent == null ? localDeadline : Math.min(localDeadline, parent.deadline);
    }

    Duration remaining() {
        Duration local = Duration.ofNanos(Math.max(0, deadline - System.nanoTime()));
        return scope == null || local.compareTo(scope.remaining()) <= 0 ? local : scope.remaining();
    }

    void ensureActive() {
        if (scope != null) {
            scope.ensureActive();
        }
        for (AgentRequestContext current = this; current != null; current = current.parent) {
            if (current.ended.get())
                throw new CancellationException("execution ended");
        }
        if (remaining().isZero())
            throw reactor.core.Exceptions
                .propagate(new java.util.concurrent.TimeoutException("execution deadline exceeded"));
    }

    boolean inactive() {
        for (AgentRequestContext current = this; current != null; current = current.parent) {
            if (current.ended.get()) {
                return true;
            }
        }
        return remaining().isZero();
    }

    void beforeTool() {
        ensureActive();
        if (scope != null) {
            scope.beforeTool();
        }
        for (AgentRequestContext current = this; current != null; current = current.parent) {
            if (current.toolCalls.incrementAndGet() > current.limits.maxToolCalls()) {
                throw new ExecutionLimitException(ExecutionLimitException.Reason.TOOL_BUDGET_EXHAUSTED);
            }
        }
    }

    Mono<Void> termination() {
        return termination.asMono();
    }

    /** 根执行在模型阶段结束后关闭受管工具入口并等待已进入同步回调退出；子执行不关闭父 gate。 */
    Mono<Void> drainRootTools() {
        if (parent != null) {
            return Mono.empty();
        }
        tools.close();
        return tools.drained();
    }

    void end() {
        ended.set(true);
        if (parent == null)
            tools.close();
        termination.tryEmitEmpty();
    }

    void childInvoker(AgentChildInvoker invoker) {
        this.childInvoker = invoker;
    }

    /** 子调用只接收显式上下文，继承执行关联与总期限，不继承主会话记忆和工具集。 */
    public ChatClientResponse callAgent(AgentRequest request) {
        return callAgent(request, null);
    }

    public ChatClientResponse callAgent(AgentRequest request,
            Supplier<? extends AgentExecutionLifecycle<ChatClientResponse>> lifecycle) {
        validateChild(request);
        checkChildBudget();
        if (childInvoker == null)
            throw new IllegalStateException("runtime delegation unavailable");
        return childInvoker.call(this, request, lifecycle);
    }

    /** 批次并发上限由可信调用方指定，结果按输入顺序返回；子请求自行创建可变上下文。 */
    public List<AgentChildResult> callAgents(List<AgentRequest> requests, int maxConcurrency,
            AgentChildFailureMode failureMode) {
        return AgentParallelCalls.call(this, requests, maxConcurrency, failureMode);
    }

    void validateChild(AgentRequest request) {
        Objects.requireNonNull(request, "request");
        if (request.executionScope() != null && request.executionScope() != scope) {
            throw new IllegalArgumentException("child cannot replace execution scope");
        }
        String agentId = request.metadata().agentId();
        if (agentId == null || agentId.isBlank()) {
            throw new AgentRequestValidationException("子 Agent 请求必须指定 agentId");
        }
        ensureActive();
        if (!delegationTargets.contains(agentId))
            throw new IllegalArgumentException("delegation target not selected: " + agentId);
    }

    private void checkChildBudget() {
        if (scope != null) {
            scope.beforeChild(executionContext.depth());
        }
        for (AgentRequestContext current = this; current != null; current = current.parent) {
            if (executionContext.depth() - current.executionContext.depth() >= current.limits.maxDepth()) {
                throw new ExecutionLimitException(ExecutionLimitException.Reason.DELEGATION_DEPTH_EXHAUSTED);
            }
            if (current.childCalls.incrementAndGet() > current.limits.maxChildCalls()) {
                throw new ExecutionLimitException(ExecutionLimitException.Reason.CHILD_BUDGET_EXHAUSTED);
            }
        }
    }

    <T> Flux<T> guardScope(Flux<T> source) {
        return scope == null ? source : scope.guard(source);
    }

    AgentRequestContext(String executionId, AgentToolResolver resolver, ObjectMapper json) {
        this(new ExecutionContext(executionId, ExecutionMetadata.empty()), resolver, json, null);
    }

    AgentRequestContext(ExecutionContext executionContext, AgentToolResolver resolver, ObjectMapper json,
            ExecutionEventPublisher events) {
        this(executionContext, resolver, json, events, ToolResultPolicy.DEFAULT);
    }

    AgentRequestContext(ExecutionContext executionContext, AgentToolResolver resolver, ObjectMapper json,
            ExecutionEventPublisher events, ToolResultPolicy toolResultPolicy) {
        this(executionContext, resolver, json, events, toolResultPolicy, Observation.NOOP);
    }

    AgentRequestContext(ExecutionContext executionContext, AgentToolResolver resolver, ObjectMapper json,
            ExecutionEventPublisher events, ToolResultPolicy toolResultPolicy, Observation observation) {
        this(executionContext, resolver, json, events, toolResultPolicy, observation, null);
    }

    AgentRequestContext(ExecutionContext executionContext, AgentToolResolver resolver, ObjectMapper json,
            ExecutionEventPublisher events, ToolResultPolicy toolResultPolicy, Observation observation,
            AgentExecution execution) {
        this.executionContext = executionContext;
        this.executionId = executionContext.executionId();
        this.events = events == null ? new ExecutionEventPublisher(executionContext, ExecutionEventSink.NOOP) : events;
        this.resolver = resolver;
        this.json = json;
        this.toolResultPolicy = Objects.requireNonNull(toolResultPolicy, "toolResultPolicy");
        this.observation = Objects.requireNonNull(observation, "observation");
        this.execution = execution;
    }

    Observation observation() {
        return observation;
    }

    public ExecutionContext executionContext() {
        return executionContext;
    }

    void publishDelta(String text) {
        events.publish((sequence, time) -> new AgentExecutionEvent.Delta(executionContext, sequence, time, text),
                false);
    }

    public String executionId() {
        return executionId;
    }

    void recordResult(Object value) {
        if (execution != null) {
            if (value instanceof org.springframework.ai.chat.client.ChatClientResponse response) {
                execution.recordUsage(response);
            }
            else if (value instanceof org.springframework.ai.chat.model.ChatResponse response) {
                execution.recordUsage(response);
            }
        }
    }

    /** 从应用 Advisor 的请求中读取当前执行上下文。 */
    public static AgentRequestContext from(ChatClientRequest request) {
        Objects.requireNonNull(request, "request");
        Object value = request.context().get(ADVISOR_CONTEXT_KEY);
        if (value instanceof AgentRequestContext execution) {
            return execution;
        }
        if (request.prompt().getOptions() instanceof ToolCallingChatOptions options) {
            var toolContext = options.getToolContext();
            value = toolContext == null ? null : toolContext.get(ADVISOR_CONTEXT_KEY);
            if (value instanceof AgentRequestContext execution) {
                return execution;
            }
        }
        throw new IllegalStateException("请求中没有 AgentRequestContext");
    }

    public static AgentRequestContext fromContext(Map<String, Object> context) {
        Object value = Objects.requireNonNull(context, "context").get(ADVISOR_CONTEXT_KEY);
        if (value instanceof AgentRequestContext execution) {
            return execution;
        }
        throw new IllegalStateException("上下文中没有 AgentRequestContext");
    }

    public List<EvidenceRecord> evidence() {
        return trace.snapshot();
    }

    /** 供业务 Advisor 记录工具以外的本次来源，例如 RAG 返回的文档引用。 */
    public void record(EvidenceRecord evidence) {
        trace.add(Objects.requireNonNull(evidence, "evidence"));
    }

    /** 选择工具是可选增强；业务使用原生工具时可直接调用 wrap。 */
    public ToolCallback[] selectTools(AgentToolRequest request) {
        long started = System.nanoTime();
        log.debug("agent.tools.select.start executionId={}", executionId);
        try {
            List<ToolCallback> tools = resolver.resolve(Objects.requireNonNull(request, "request"));
            if (tools == null) {
                throw new IllegalArgumentException("toolResolver 返回了 null");
            }
            var unique = new LinkedHashMap<String, ToolCallback>();
            for (ToolCallback tool : tools) {
                if (tool == null || tool.getToolDefinition() == null) {
                    throw new IllegalArgumentException("toolResolver 返回了无效工具");
                }
                String name = tool.getToolDefinition().name();
                if (name == null || name.isBlank()) {
                    throw new IllegalArgumentException("toolResolver 返回了无名称工具");
                }
                if (unique.putIfAbsent(name, tool) != null) {
                    throw new IllegalArgumentException("toolResolver 返回了重复工具: " + name);
                }
            }
            var callbacks = unique.values().stream().map(this::wrap).toArray(ToolCallback[]::new);
            unique.values()
                .stream()
                .filter(AgentDelegationTool.class::isInstance)
                .map(AgentDelegationTool.class::cast)
                .forEach(tool -> delegationTargets.add(tool.targetAgentId()));
            log.info("Agent 已准备工具：{}。", unique.keySet());
            log.debug("agent.tools.select.end executionId={} status=SUCCEEDED durationMs={} toolCount={} tools={}",
                    executionId, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started), callbacks.length,
                    unique.keySet());
            return callbacks;
        }
        catch (RuntimeException | Error error) {
            log.warn("Agent 无法准备工具，执行将停止：{}。", ExecutionDiagnostics.typeName(error));
            log.debug("agent.tools.select.end executionId={} status=FAILED durationMs={} errorType={}", executionId,
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started), error.getClass().getName());
            throw error;
        }
    }

    /** 装饰业务原生回调，不经过工具选择器。包装结果仅供本次执行使用。 */
    public ToolCallback wrap(ToolCallback tool) {
        return new EvidenceToolCallback(Objects.requireNonNull(tool, "tool"), trace, json, executionContext, events,
                call -> tools.invoke(() -> {
                    beforeTool();
                    return call.get();
                }), !(tool instanceof AgentDelegationTool), toolResultPolicy);
    }

    public ToolCallbackProvider wrap(ToolCallbackProvider provider) {
        Objects.requireNonNull(provider, "provider");
        return () -> java.util.Arrays.stream(provider.getToolCallbacks()).map(this::wrap).toArray(ToolCallback[]::new);
    }

    public void markBlocked() {
        blocked = true;
    }

    /** 应用 Advisor 可提交本次调用的最终回答；平台只负责在执行结束时发布它。 */
    public void setAnswerOverride(AgentClient.Answer answer) {
        answerOverride = Objects.requireNonNull(answer, "answer");
        if (answer.evidenceStatus() == AnswerEvidenceStatus.BLOCKED) {
            blocked = true;
        }
    }

    public void blockStream() {
        streamBlocked = true;
    }

    boolean isStreamBlocked() {
        return streamBlocked;
    }

    AgentClient.Answer answerOverride() {
        return answerOverride;
    }

    boolean isBlocked() {
        return blocked;
    }

    int toolCallCount() {
        return toolCalls.get();
    }

    EvidenceTrace trace() {
        return trace;
    }

}
