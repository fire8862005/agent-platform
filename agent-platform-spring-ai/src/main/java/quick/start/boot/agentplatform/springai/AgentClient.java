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

    private final AgentClientConfig config;

    private final AgentRequestExecutor executor;

    private final AgentProperties properties;

    private final EvidencePolicy evidencePolicy;

    AgentClient(AgentClientConfig config, AgentRequestExecutor executor, AgentProperties properties) {
        this.config = Objects.requireNonNull(config, "config");
        this.executor = Objects.requireNonNull(executor, "executor");
        this.properties = Objects.requireNonNull(properties, "properties");
        this.evidencePolicy = config.evidencePolicy();
    }

    public String id() {
        return config.id();
    }

    public Answer answer(AgentRequest request) {
        return answer(request, null);
    }

    public Answer answer(AgentRequest request, Supplier<? extends AgentExecutionLifecycle<Answer>> lifecycle) {
        return answer(request, lifecycle, null);
    }

    Answer answer(AgentRequest request, Supplier<? extends AgentExecutionLifecycle<Answer>> lifecycle,
            AgentChildInvoker invoker) {
        validateAnswer(request);
        var prepared = request.materializeContext().bind(config.id());
        return executor.managedAnswer(prepared, config, lifecycle, invoker, (execution, history) -> {
            String text = prompt(prepared, execution, history).call().content();
            validateOutputLength(text == null ? 0 : text.length());
            return finish(text, execution);
        });
    }

    public Flux<AgentStreamEvent> answerStream(AgentRequest request) {
        return answerStream(request, null);
    }

    /**
     * 创建一个延迟启动的文本流及独立的受管工具退出信号。
     */
    public AgentStreamExecution streamExecution(AgentRequest request) {
        validateAnswer(request);
        return new AgentStreamExecution(tools -> answerStream(request, null, null, tools));
    }

    public Flux<AgentStreamEvent> answerStream(AgentRequest request,
            Supplier<? extends AgentExecutionLifecycle<Answer>> lifecycle) {
        return answerStream(request, lifecycle, null, null);
    }

    Flux<AgentStreamEvent> answerStream(AgentRequest request,
            Supplier<? extends AgentExecutionLifecycle<Answer>> lifecycle, AgentChildInvoker invoker,
            ManagedToolCalls tools) {
        validateAnswer(request);
        return Flux.defer(() -> {
            var prepared = request.materializeContext().bind(config.id());
            var answer = new StringBuilder();
            var outputLength = new java.util.concurrent.atomic.AtomicLong();
            return executor.streamAnswer(prepared, config, lifecycle, invoker, tools, (execution, history) -> {
                var content = Flux.<String>defer(() -> prompt(prepared, execution, history).stream().content())
                    .doOnNext(text -> validateOutputLength(outputLength.addAndGet(text.length())))
                    .filter(text -> !execution.isStreamBlocked() && evidencePolicy.allowStream(execution.trace()))
                    .<AgentStreamEvent>map(text -> {
                        answer.append(text);
                        execution.publishDelta(text);
                        return new AgentStreamEvent.Delta(execution.executionId(), text, prepared.contentFormat());
                    });
                return Flux.<AgentStreamEvent>just(new AgentStreamEvent.Start(execution.executionId()))
                    .concatWith(content);
            }, execution -> finish(answer.toString(), execution));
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
        rejectAutoHistoryForNonAnswer("entity");
        validate(request);
        var prepared = request.materializeContext().bind(config.id());
        return executor.managedCall(prepared.metadata(), execution -> {
            execution.childInvoker(invoker);
            var response = prompt(prepared, execution).call().responseEntity(converter);
            execution.recordResult(response.response());
            return response.entity();
        }, lifecycle, config.toolResolver(), null, executionPolicy(prepared), prepared.executionScope());
    }

    private <T> T call(AgentRequest request, AgentRequestContext parent,
            Supplier<? extends AgentExecutionLifecycle<T>> lifecycle, AgentChildInvoker invoker,
            Function<ChatClient.CallResponseSpec, T> result) {
        rejectAutoHistoryForNonAnswer("chatResponse");
        validate(request);
        var prepared = request.materializeContext().bind(config.id());
        return executor.managedCall(prepared.metadata(), execution -> {
            execution.childInvoker(invoker);
            return result.apply(prompt(prepared, execution).call());
        }, lifecycle, config.toolResolver(), parent, executionPolicy(prepared), prepared.executionScope());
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
        rejectAutoHistoryForNonAnswer("chatResponseStream");
        validate(request);
        return Flux.defer(() -> {
            var prepared = request.materializeContext().bind(config.id());
            return executor.stream(prepared.metadata(), execution -> {
                execution.childInvoker(invoker);
                return prompt(prepared, execution).stream().chatClientResponse();
            }, lifecycle, config.toolResolver(), null, executionPolicy(prepared), prepared.executionScope());
        });
    }

    private void validateAnswer(AgentRequest request) {
        validate(request);
        if (config.answerHistory() != null) {
            config.answerHistory().validate(request);
        }
    }

    private void rejectAutoHistoryForNonAnswer(String entrypoint) {
        if (config.answerHistory() != null) {
            throw new IllegalStateException("automatic text history is not supported for " + entrypoint
                    + "; use ConversationSupport.execute with a client without automatic history");
        }
    }

    private void validate(AgentRequest request) {
        Objects.requireNonNull(request, "request");
        if (request.executionScope() != null) {
            request.executionScope().ensureActive();
        }
        validateMessage(request.message(), properties.maxMessageLength());
        request.bind(config.id());
        validateManagedMemory(request);
    }

    private void validateManagedMemory(AgentRequest request) {
        var clientMemory = config.managedMemoryAdvisor();
        var requestMemory = request.requiredMemoryAdvisor();
        if (clientMemory == null && requestMemory == null) {
            return;
        }
        if (clientMemory == null) {
            throw new IllegalArgumentException("client does not have the required AgentConversations memory installed");
        }
        if (requestMemory == null) {
            throw new IllegalArgumentException("request must be created by the bound AgentConversations");
        }
        if (clientMemory != requestMemory) {
            throw new IllegalArgumentException("request belongs to a different AgentConversations instance");
        }
        String expectedId = AgentConversations.deriveStorageId(config.managedMemoryNamespace(), request.metadata());
        if (!expectedId.equals(request.memoryConversationId())) {
            throw new IllegalArgumentException("managed memory conversation id mismatch");
        }
    }

    private ChatClient.ChatClientRequestSpec prompt(AgentRequest request, AgentRequestContext execution) {
        return PreparedRequestAssembly.assemble(config, request, execution, List.of());
    }

    private ChatClient.ChatClientRequestSpec prompt(AgentRequest request, AgentRequestContext execution,
            List<org.springframework.ai.chat.messages.Message> history) {
        return PreparedRequestAssembly.assemble(config, request, execution, history);
    }

    private AgentExecutionPolicy executionPolicy(AgentRequest request) {
        return config.executionPolicy().restrict(request.executionPolicy());
    }

    private Answer finish(String text, AgentRequestContext execution) {
        Answer result = execution.answerOverride() != null
                ? evidencePolicy.evaluateOverride(execution.answerOverride(), execution.trace(),
                        execution.executionId())
                : evidencePolicy.evaluate(text, execution.trace(), execution.executionId());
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
