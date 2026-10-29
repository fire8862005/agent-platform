package com.example.agentplatform.springai;

import com.example.agentplatform.core.ExecutionMetadata;
import com.example.agentplatform.core.EvidenceRecord;
import com.example.agentplatform.springai.config.AgentProperties;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.function.Function;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientResponse;
import reactor.core.publisher.Flux;

/** 文本问答的便捷组合；任意原生输入/输出通过 AgentRequestExecutor 接入。 */
public final class AgentChatService {

    private final ChatClient client;

    private final AgentRequestExecutor executor;

    private final AgentToolResolver resolver;

    private final AgentProperties properties;

    private final EvidencePolicy evidencePolicy;

    public AgentChatService(ChatClient client, AgentRequestExecutor executor, AgentProperties properties,
            EvidencePolicy evidencePolicy) {
        this(client, executor, properties, evidencePolicy,
                Objects.requireNonNull(executor, "executor").defaultToolResolver());
    }

    public AgentChatService(ChatClient client, AgentRequestExecutor executor, AgentProperties properties,
            EvidencePolicy evidencePolicy, AgentToolResolver resolver) {
        this.client = Objects.requireNonNull(client, "client");
        this.executor = Objects.requireNonNull(executor, "executor");
        this.resolver = Objects.requireNonNull(resolver, "resolver");
        this.properties = Objects.requireNonNull(properties, "properties");
        this.evidencePolicy = Objects.requireNonNull(evidencePolicy, "evidencePolicy");
    }

    public Answer answer(String message, Map<String, Object> context) {
        return answer(message, context, prompt -> {
        });
    }

    /** configure 只配置本次文本请求，执行交给便捷入口。 */
    public Answer answer(String message, Map<String, Object> context,
            Consumer<ChatClient.ChatClientRequestSpec> configure) {
        return answer(message, context, configure, null);
    }

    public Answer answer(String message, Map<String, Object> context,
            Consumer<ChatClient.ChatClientRequestSpec> configure,
            Supplier<? extends AgentExecutionLifecycle<Answer>> lifecycle) {
        return answer(ExecutionMetadata.empty(), message, context, configure, lifecycle);
    }

    public Answer answer(ExecutionMetadata metadata, String message, Map<String, Object> context,
            Consumer<ChatClient.ChatClientRequestSpec> configure,
            Supplier<? extends AgentExecutionLifecycle<Answer>> lifecycle) {
        validateMessage(message, properties.maxMessageLength());
        Objects.requireNonNull(configure, "configure");
        var request = new AgentToolRequest(message, context);
        return executor.call(metadata, execution -> {
            String text = prompt(request, configure, execution).call().content();
            validateOutputLength(text == null ? 0 : text.length());
            return finish(text, execution);
        }, lifecycle, resolver);
    }

    public Flux<AgentStreamEvent> answerStream(String message, Map<String, Object> context) {
        return answerStream(message, context, prompt -> {
        });
    }

    public Flux<AgentStreamEvent> answerStream(String message, Map<String, Object> context,
            Consumer<ChatClient.ChatClientRequestSpec> configure) {
        return answerStream(message, context, configure, null);
    }

    public Flux<AgentStreamEvent> answerStream(String message, Map<String, Object> context,
            Consumer<ChatClient.ChatClientRequestSpec> configure,
            Supplier<? extends AgentExecutionLifecycle<Answer>> lifecycle) {
        return answerStream(ExecutionMetadata.empty(), message, context, configure, lifecycle);
    }

    public Flux<AgentStreamEvent> answerStream(ExecutionMetadata metadata, String message, Map<String, Object> context,
            Consumer<ChatClient.ChatClientRequestSpec> configure,
            Supplier<? extends AgentExecutionLifecycle<Answer>> lifecycle) {
        validateMessage(message, properties.maxMessageLength());
        Objects.requireNonNull(configure, "configure");
        var request = new AgentToolRequest(message, context);
        return executor.stream(metadata, execution -> {
            var answer = new StringBuilder();
            var outputLength = new java.util.concurrent.atomic.AtomicLong();
            var content = Flux.defer(() -> prompt(request, configure, execution).stream().content())
                .doOnNext(text -> validateOutputLength(outputLength.addAndGet(text.length())))
                .filter(text -> !execution.isStreamBlocked() && evidencePolicy.allowStream(execution.trace()))
                .<AgentStreamEvent>map(text -> {
                    answer.append(text);
                    execution.publishDelta(text);
                    return new AgentStreamEvent.Delta(execution.executionId(), text);
                })
                .concatWith(Flux
                    .defer(() -> Flux.just(new AgentStreamEvent.Complete(finish(answer.toString(), execution)))));
            return Flux.<AgentStreamEvent>just(new AgentStreamEvent.Start(execution.executionId())).concatWith(content);
        }, lifecycle == null ? null : () -> answerLifecycle(lifecycle.get()), resolver);
    }

    /** 执行应用自定义的原生 Spring AI 流；平台不解析或改写响应。 */
    public <T> Flux<T> executeStream(ExecutionMetadata metadata, Function<AgentRequestContext, Flux<T>> operation,
            Supplier<? extends AgentExecutionLifecycle<T>> lifecycle) {
        Objects.requireNonNull(metadata, "metadata");
        Objects.requireNonNull(operation, "operation");
        return executor.stream(metadata, operation, lifecycle, resolver);
    }

    /** 执行应用自定义的原生 Spring AI 调用；平台不改变返回值类型。 */
    public <T> T execute(ExecutionMetadata metadata, Function<AgentRequestContext, T> operation,
            Supplier<? extends AgentExecutionLifecycle<T>> lifecycle) {
        Objects.requireNonNull(metadata, "metadata");
        Objects.requireNonNull(operation, "operation");
        return executor.call(metadata, operation, lifecycle, resolver);
    }

    private AgentExecutionLifecycle<AgentStreamEvent> answerLifecycle(AgentExecutionLifecycle<Answer> delegate) {
        Objects.requireNonNull(delegate, "lifecycle factory returned null");
        return new AgentExecutionLifecycle<>() {
            @Override
            public void onStart(AgentRequestContext context) {
                delegate.onStart(context);
            }

            @Override
            public void onResult(AgentStreamEvent event) {
                if (event instanceof AgentStreamEvent.Complete complete) {
                    delegate.onResult(complete.result());
                }
            }

            @Override
            public void onComplete() {
                delegate.onComplete();
            }

            @Override
            public void onError(Throwable error) {
                delegate.onError(error);
            }

            @Override
            public void onCancel() {
                delegate.onCancel();
            }

            @Override
            public void close() {
                delegate.close();
            }
        };
    }

    /** 平台组装完整请求，保留原生响应；正文解析和业务协议由应用处理。 */
    public Flux<ChatClientResponse> chatStream(ExecutionMetadata metadata, AgentToolRequest request,
            Consumer<ChatClient.ChatClientRequestSpec> configure) {
        return chatStream(metadata, request, configure, null, null);
    }

    public Flux<ChatClientResponse> chatStream(ExecutionMetadata metadata, AgentToolRequest request,
            Consumer<ChatClient.ChatClientRequestSpec> configure,
            Supplier<? extends AgentExecutionLifecycle<ChatClientResponse>> lifecycle) {
        return chatStream(metadata, request, configure, lifecycle, null);
    }

    Flux<ChatClientResponse> chatStream(ExecutionMetadata metadata, AgentToolRequest request,
            Consumer<ChatClient.ChatClientRequestSpec> configure,
            Supplier<? extends AgentExecutionLifecycle<ChatClientResponse>> lifecycle, AgentChildInvoker invoker) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(configure, "configure");
        return executor.stream(metadata, execution -> {
            execution.childInvoker(invoker);
            return managedPrompt(request, configure, execution).stream().chatClientResponse();
        }, lifecycle, resolver);
    }

    public ChatClientResponse chat(ExecutionMetadata metadata, AgentToolRequest request,
            Consumer<ChatClient.ChatClientRequestSpec> configure) {
        return chat(metadata, request, configure, null, null, null);
    }

    public ChatClientResponse chat(ExecutionMetadata metadata, AgentToolRequest request,
            Consumer<ChatClient.ChatClientRequestSpec> configure,
            Supplier<? extends AgentExecutionLifecycle<ChatClientResponse>> lifecycle) {
        return chat(metadata, request, configure, null, lifecycle, null);
    }

    ChatClientResponse chat(ExecutionMetadata metadata, AgentToolRequest request,
            Consumer<ChatClient.ChatClientRequestSpec> configure, AgentRequestContext parent,
            Supplier<? extends AgentExecutionLifecycle<ChatClientResponse>> lifecycle, AgentChildInvoker invoker) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(configure, "configure");
        return executor.managedCall(metadata, execution -> {
            execution.childInvoker(invoker);
            return managedPrompt(request, configure, execution).call().chatClientResponse();
        }, lifecycle, resolver, parent);
    }

    private ChatClient.ChatClientRequestSpec managedPrompt(AgentToolRequest request,
            Consumer<ChatClient.ChatClientRequestSpec> configure, AgentRequestContext execution) {
        var toolContext = new LinkedHashMap<String, Object>(request.context());
        toolContext.put(AgentRequestContext.ADVISOR_CONTEXT_KEY, execution);
        var prompt = client.prompt().user(request.message());
        configure.accept(prompt);
        var callbacks = execution.selectTools(new AgentToolRequest(request.message(), toolContext));
        return prompt.toolContext(toolContext)
            .advisors(spec -> spec.param(AgentRequestContext.ADVISOR_CONTEXT_KEY, execution)
                .advisors(new ManagedToolsAdvisor(callbacks)));
    }

    private ChatClient.ChatClientRequestSpec prompt(AgentToolRequest request,
            Consumer<ChatClient.ChatClientRequestSpec> configure, AgentRequestContext execution) {
        var toolContext = new LinkedHashMap<String, Object>(request.context());
        toolContext.put(AgentRequestContext.ADVISOR_CONTEXT_KEY, execution);
        var callbacks = execution.selectTools(new AgentToolRequest(request.message(), toolContext));
        var prompt = client.prompt().user(request.message());
        configure.accept(prompt);
        prompt.advisors(spec -> spec.param(AgentRequestContext.ADVISOR_CONTEXT_KEY, execution));
        // 此注入顺序仅属于文本便捷入口，通用执行器不会改写业务请求。
        return prompt.toolCallbacks(callbacks).toolContext(toolContext);
    }

    private Answer finish(String text, AgentRequestContext execution) {
        if (execution.answerOverride() != null) {
            return execution.answerOverride();
        }
        Answer result = evidencePolicy.evaluate(text, execution.trace(), execution.executionId());
        if (result.evidenceStatus() == AnswerEvidenceStatus.BLOCKED) {
            execution.markBlocked();
        }
        return result;
    }

    static void validateMessage(String message, int maxMessageLength) {
        if (message == null || message.isBlank() || message.length() > maxMessageLength) {
            throw new AgentRequestValidationException("问题长度必须为 1–" + maxMessageLength + " 字符");
        }
    }

    private void validateOutputLength(long length) {
        if (length > properties.maxOutputLength()) {
            throw new IllegalStateException("模型输出超过长度限制");
        }
    }

    public record Answer(String answer, AnswerEvidenceStatus evidenceStatus, String notice,
            List<EvidenceRecord> evidence, String executionId) {
    }

}
