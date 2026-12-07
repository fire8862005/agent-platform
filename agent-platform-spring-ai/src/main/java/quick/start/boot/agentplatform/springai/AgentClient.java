package quick.start.boot.agentplatform.springai;

import quick.start.boot.agentplatform.core.EvidenceRecord;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.function.Function;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.core.ParameterizedTypeReference;
import reactor.core.publisher.Flux;
import tools.jackson.core.exc.StreamReadException;
import tools.jackson.databind.exc.MismatchedInputException;

/** 一个已绑定定义的 Agent；文本和原生响应共用请求、工具治理及生命周期。 */
public final class AgentClient {

    private final AgentDefinition definition;

    private final AgentRequestExecutor executor;

    private final AgentProperties properties;

    private final EvidencePolicy evidencePolicy;

    AgentClient(AgentDefinition definition, AgentRequestExecutor executor, AgentProperties properties) {
        this.definition = Objects.requireNonNull(definition, "definition");
        this.executor = Objects.requireNonNull(executor, "executor");
        this.properties = Objects.requireNonNull(properties, "properties");
        this.evidencePolicy = definition.evidencePolicy();
    }

    public Answer answer(AgentRequest request) {
        return answer(request, null);
    }

    public Answer answer(AgentRequest request, Supplier<? extends AgentExecutionLifecycle<Answer>> lifecycle) {
        return answer(request, lifecycle, null);
    }

    Answer answer(AgentRequest request, Supplier<? extends AgentExecutionLifecycle<Answer>> lifecycle,
            AgentChildInvoker invoker) {
        validate(request);
        var prepared = request.materializeContext().bind(definition.id());
        return executor.managedCall(prepared.metadata(), execution -> {
            execution.childInvoker(invoker);
            String text = prompt(prepared, execution).call().content();
            validateOutputLength(text == null ? 0 : text.length());
            return finish(text, execution);
        }, lifecycle, definition.toolResolver(), null, executionPolicy(prepared), prepared.executionScope());
    }

    public Flux<AgentStreamEvent> answerStream(AgentRequest request) {
        return answerStream(request, null);
    }

    /**
     * 创建一个延迟启动的文本流及独立的受管工具退出信号。
     */
    public AgentStreamExecution streamExecution(AgentRequest request) {
        return new AgentStreamExecution(tools -> answerStream(request, null, null, tools));
    }

    public Flux<AgentStreamEvent> answerStream(AgentRequest request,
            Supplier<? extends AgentExecutionLifecycle<Answer>> lifecycle) {
        return answerStream(request, lifecycle, null, null);
    }

    Flux<AgentStreamEvent> answerStream(AgentRequest request,
            Supplier<? extends AgentExecutionLifecycle<Answer>> lifecycle, AgentChildInvoker invoker,
            ManagedToolCalls tools) {
        validate(request);
        return Flux.defer(() -> {
            var prepared = request.materializeContext().bind(definition.id());
            return executor.stream(prepared.metadata(), execution -> {
                execution.childInvoker(invoker);
                var answer = new StringBuilder();
                var outputLength = new java.util.concurrent.atomic.AtomicLong();
                var content = Flux.defer(() -> prompt(prepared, execution).stream().content())
                    .doOnNext(text -> validateOutputLength(outputLength.addAndGet(text.length())))
                    .filter(text -> !execution.isStreamBlocked() && evidencePolicy.allowStream(execution.trace()))
                    .<AgentStreamEvent>map(text -> {
                        answer.append(text);
                        execution.publishDelta(text);
                        return new AgentStreamEvent.Delta(execution.executionId(), text, prepared.contentFormat());
                    })
                    .concatWith(Flux
                        .defer(() -> Flux.just(new AgentStreamEvent.Complete(finish(answer.toString(), execution)))));
                return Flux.<AgentStreamEvent>just(new AgentStreamEvent.Start(execution.executionId()))
                    .concatWith(content);
            }, lifecycle == null ? null : () -> answerLifecycle(lifecycle.get()), definition.toolResolver(), null,
                    executionPolicy(prepared), prepared.executionScope(), tools);
        });
    }

    public ChatClientResponse chatResponse(AgentRequest request) {
        return chatResponse(request, null);
    }

    public ChatClientResponse chatResponse(AgentRequest request,
            Supplier<? extends AgentExecutionLifecycle<ChatClientResponse>> lifecycle) {
        return chatResponse(request, null, lifecycle, null);
    }

    ChatClientResponse chatResponse(AgentRequest request, AgentRequestContext parent,
            Supplier<? extends AgentExecutionLifecycle<ChatClientResponse>> lifecycle, AgentChildInvoker invoker) {
        return call(request, parent, lifecycle, invoker, ChatClient.CallResponseSpec::chatClientResponse);
    }

    /** 结构化转换在托管边界内完成；转换失败不会提交成功生命周期。 */
    public <T> T entity(AgentRequest request, Class<T> type) {
        return entity(request, type, null);
    }

    public <T> T entity(AgentRequest request, Class<T> type, Supplier<? extends AgentExecutionLifecycle<T>> lifecycle) {
        Objects.requireNonNull(type, "type");
        return entity(request, ParameterizedTypeReference.forType(type), lifecycle);
    }

    public <T> T entity(AgentRequest request, ParameterizedTypeReference<T> type) {
        return entity(request, type, null);
    }

    public <T> T entity(AgentRequest request, ParameterizedTypeReference<T> type,
            Supplier<? extends AgentExecutionLifecycle<T>> lifecycle) {
        return entity(request, type, lifecycle, null);
    }

    <T> T entity(AgentRequest request, ParameterizedTypeReference<T> type,
            Supplier<? extends AgentExecutionLifecycle<T>> lifecycle, AgentChildInvoker invoker) {
        Objects.requireNonNull(type, "type");
        var converter = new BeanOutputConverter<T>(type) {
            @Override
            public T convert(String source) {
                try {
                    return super.convert(source);
                }
                catch (StreamReadException | MismatchedInputException error) {
                    throw new AgentOutputConversionException(error);
                }
            }
        };
        return entity(request, converter, lifecycle, invoker);
    }

    /** 领域协议可以提供严格转换器，转换仍处于托管生命周期内。 */
    public <T> T entity(AgentRequest request, org.springframework.ai.converter.StructuredOutputConverter<T> converter) {
        return entity(request, converter, null, null);
    }

    private <T> T entity(AgentRequest request, org.springframework.ai.converter.StructuredOutputConverter<T> converter,
            Supplier<? extends AgentExecutionLifecycle<T>> lifecycle, AgentChildInvoker invoker) {
        Objects.requireNonNull(converter, "converter");
        validate(request);
        var prepared = request.materializeContext().bind(definition.id());
        return executor.managedCall(prepared.metadata(), execution -> {
            execution.childInvoker(invoker);
            var response = prompt(prepared, execution).call().responseEntity(converter);
            execution.recordResult(response.response());
            return response.entity();
        }, lifecycle, definition.toolResolver(), null, executionPolicy(prepared), prepared.executionScope());
    }

    private <T> T call(AgentRequest request, AgentRequestContext parent,
            Supplier<? extends AgentExecutionLifecycle<T>> lifecycle, AgentChildInvoker invoker,
            Function<ChatClient.CallResponseSpec, T> result) {
        validate(request);
        var prepared = request.materializeContext().bind(definition.id());
        return executor.managedCall(prepared.metadata(), execution -> {
            execution.childInvoker(invoker);
            return result.apply(prompt(prepared, execution).call());
        }, lifecycle, definition.toolResolver(), parent, executionPolicy(prepared), prepared.executionScope());
    }

    public Flux<ChatClientResponse> chatResponseStream(AgentRequest request) {
        return chatResponseStream(request, null);
    }

    public Flux<ChatClientResponse> chatResponseStream(AgentRequest request,
            Supplier<? extends AgentExecutionLifecycle<ChatClientResponse>> lifecycle) {
        return chatResponseStream(request, lifecycle, null);
    }

    Flux<ChatClientResponse> chatResponseStream(AgentRequest request,
            Supplier<? extends AgentExecutionLifecycle<ChatClientResponse>> lifecycle, AgentChildInvoker invoker) {
        validate(request);
        return Flux.defer(() -> {
            var prepared = request.materializeContext().bind(definition.id());
            return executor.stream(prepared.metadata(), execution -> {
                execution.childInvoker(invoker);
                return prompt(prepared, execution).stream().chatClientResponse();
            }, lifecycle, definition.toolResolver(), null, executionPolicy(prepared), prepared.executionScope());
        });
    }

    private void validate(AgentRequest request) {
        Objects.requireNonNull(request, "request");
        if (request.executionScope() != null) {
            request.executionScope().ensureActive();
        }
        validateMessage(request.message(), properties.maxMessageLength());
        request.bind(definition.id());
    }

    private ChatClient.ChatClientRequestSpec prompt(AgentRequest request, AgentRequestContext execution) {
        return PreparedRequestAssembly.assemble(definition, request, execution);
    }

    private AgentExecutionPolicy executionPolicy(AgentRequest request) {
        return definition.executionPolicy().restrict(request.executionPolicy());
    }

    private AgentExecutionLifecycle<AgentStreamEvent> answerLifecycle(AgentExecutionLifecycle<Answer> delegate) {
        Objects.requireNonNull(delegate, "lifecycle factory returned null");
        return new AgentExecutionLifecycle<>() {
            @Override
            public void onStart(AgentRequestContext context) {
                delegate.onStart(context);
            }

            @Override
            public void onPrepared(AgentPreparationResult result, AgentPreparationContext context) {
                delegate.onPrepared(result, context);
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
