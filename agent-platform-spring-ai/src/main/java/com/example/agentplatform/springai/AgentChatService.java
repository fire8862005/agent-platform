package com.example.agentplatform.springai;

import com.example.agentplatform.core.EvidenceRecord;
import com.example.agentplatform.springai.config.AgentProperties;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.springframework.ai.chat.client.ChatClient;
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
        validateMessage(message);
        Objects.requireNonNull(configure, "configure");
        var request = new AgentToolRequest(message, context);
        return executor.call(execution -> {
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
        validateMessage(message);
        Objects.requireNonNull(configure, "configure");
        var request = new AgentToolRequest(message, context);
        return executor.stream(execution -> {
            var answer = new StringBuilder();
            var outputLength = new java.util.concurrent.atomic.AtomicLong();
            var content = Flux.defer(() -> prompt(request, configure, execution).stream().content())
                .doOnNext(text -> validateOutputLength(outputLength.addAndGet(text.length())))
                .filter(text -> !execution.isStreamBlocked() && evidencePolicy.allowStream(execution.trace()))
                .<AgentStreamEvent>map(text -> {
                    answer.append(text);
                    return new AgentStreamEvent.Delta(execution.executionId(), text);
                })
                .concatWith(Flux
                    .defer(() -> Flux.just(new AgentStreamEvent.Complete(finish(answer.toString(), execution)))));
            return Flux.<AgentStreamEvent>just(new AgentStreamEvent.Start(execution.executionId())).concatWith(content);
        }, lifecycle == null ? null : () -> answerLifecycle(lifecycle.get()), resolver);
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

    private ChatClient.ChatClientRequestSpec prompt(AgentToolRequest request,
            Consumer<ChatClient.ChatClientRequestSpec> configure, AgentRequestContext execution) {
        var callbacks = execution.selectTools(request);
        var prompt = client.prompt();
        prompt.advisors(spec -> spec.param(AgentRequestContext.ADVISOR_CONTEXT_KEY, execution));
        configure.accept(prompt);
        var toolContext = new LinkedHashMap<String, Object>(request.context());
        toolContext.put(AgentRequestContext.ADVISOR_CONTEXT_KEY, execution);
        // 此注入顺序仅属于文本便捷入口，通用执行器不会改写业务请求。
        return prompt.user(request.message()).toolCallbacks(callbacks).toolContext(toolContext);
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

    private void validateMessage(String message) {
        if (message == null || message.isBlank() || message.length() > properties.maxMessageLength()) {
            throw new AgentRequestValidationException("问题长度必须为 1–" + properties.maxMessageLength() + " 字符");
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
