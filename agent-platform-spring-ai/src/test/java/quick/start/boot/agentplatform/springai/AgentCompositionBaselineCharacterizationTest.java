package quick.start.boot.agentplatform.springai;

import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import reactor.core.publisher.Flux;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

/** 步骤 1 现役行为特征测试：固定现有同步生命周期、流式格式、资源释放与 answerOverride 契约。 */
class AgentCompositionBaselineCharacterizationTest {

    private static AgentClientFactory factory(AgentExecutionMetrics metrics) {
        var timeout = Duration.ofSeconds(5);
        var properties = new AgentProperties(2000, 32000, "", timeout, timeout, timeout);
        var executor = new AgentRequestExecutor(ignored -> List.of(), new ObjectMapper(), properties,
                ObservationRegistry.NOOP, quick.start.boot.agentplatform.core.ExecutionEventSink.NOOP,
                AgentExecutionLimits.DEFAULT, ToolResultPolicy.DEFAULT, metrics);
        return new AgentClientFactory(executor, properties);
    }

    private static ChatModel singleTextModel(String text) {
        return new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
            }

            @Override
            public Flux<ChatResponse> stream(Prompt prompt) {
                return Flux.just(call(prompt));
            }
        };
    }

    @Test
    void syncAnswerRunsPreparationCleanupBeforeLifecycleCompleteAndRecordsMetrics() {
        var events = new CopyOnWriteArrayList<String>();
        var outcomes = new CopyOnWriteArrayList<AgentExecutionMetrics.Outcome>();
        var factory = factory(m -> outcomes.add(m.outcome()));
        var client = factory.builder("baseline", ChatClient.builder(singleTextModel("ok"))).build();

        var request = AgentRequest.builder("hello").contentFormat(AgentContentFormat.MARKDOWN).prepare((input, ctx) -> {
            ctx.register(() -> events.add("prepare-resource-close"));
            return AgentPreparationResult.empty();
        }).build();

        var answer = client.answer(request, () -> new AgentExecutionLifecycle<>() {
            @Override
            public void onStart(AgentRequestContext context) {
                events.add("start");
            }

            @Override
            public void onPrepared(AgentPreparationResult result, AgentPreparationContext context) {
                events.add("prepared");
            }

            @Override
            public void onResult(AgentClient.Answer result) {
                events.add("result:" + result.answer());
            }

            @Override
            public void onComplete() {
                events.add("complete");
            }

            @Override
            public void close() {
                events.add("close");
            }
        });

        assertThat(answer.answer()).isEqualTo("ok");
        assertThat(events).containsExactly("start", "prepared", "result:ok", "prepare-resource-close", "complete",
                "close");
        assertThat(outcomes).containsExactly(AgentExecutionMetrics.Outcome.SUCCEEDED);
    }

    @Test
    void streamPreservesDeclaredContentFormatOnDeltaEvents() {
        var factory = factory(AgentExecutionMetrics.NOOP);
        var client = factory.builder("baseline-stream", ChatClient.builder(singleTextModel("md"))).build();
        var request = AgentRequest.builder("hello").contentFormat(AgentContentFormat.MARKDOWN).build();

        var streamEvents = client.answerStream(request).collectList().block(Duration.ofSeconds(5));
        assertThat(streamEvents).hasSize(3);
        assertThat(streamEvents.get(1)).isInstanceOfSatisfying(AgentStreamEvent.Delta.class, delta -> {
            assertThat(delta.text()).isEqualTo("md");
            assertThat(delta.format()).isEqualTo(AgentContentFormat.MARKDOWN);
        });
    }

    @Test
    void answerOverrideTakesEffectForDefaultEvidencePolicyWithoutReEvaluating() {
        var factory = factory(AgentExecutionMetrics.NOOP);
        var overrideAdvisor = new CallAdvisor() {
            @Override
            public String getName() {
                return "override";
            }

            @Override
            public int getOrder() {
                return 0;
            }

            @Override
            public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
                var execution = AgentRequestContext.from(request);
                var response = chain.nextCall(request);
                execution.setAnswerOverride(new AgentClient.Answer("overridden", AnswerEvidenceStatus.NO_SOURCE,
                        "advisor", List.of(), execution.executionId()));
                return response;
            }
        };
        var client = factory
            .builder("baseline-override", ChatClient.builder(singleTextModel("raw")).defaultAdvisors(overrideAdvisor))
            .build();

        var answer = client.answer(AgentRequest.of("hello"));
        assertThat(answer.answer()).isEqualTo("overridden");
        assertThat(answer.notice()).isEqualTo("advisor");
    }

}
