package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.springai.AgentClientFactory;
import quick.start.boot.agentplatform.springai.AgentDefinition;
import quick.start.boot.agentplatform.springai.AgentRequest;
import quick.start.boot.agentplatform.core.EvidenceRecord;
import quick.start.boot.agentplatform.core.EvidenceTrace;
import quick.start.boot.agentplatform.core.RetrievalSource;
import quick.start.boot.agentplatform.core.ToolEvidence;
import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.springai.AgentStreamEvent;
import quick.start.boot.agentplatform.springai.AgentRequestExecutor;
import quick.start.boot.agentplatform.springai.AnswerEvidenceStatus;
import quick.start.boot.agentplatform.springai.EvidencePolicy;
import quick.start.boot.agentplatform.springai.StrictEvidencePolicy;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import reactor.core.publisher.Flux;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class EvidencePolicyTest {

    @Test
    void retrievalSourcesAreRecordedSeparatelyFromToolResults() {
        var trace = new EvidenceTrace();
        trace.add(new RetrievalSource("product-rag", "manual-1", "doc-1", "chunk-2", "products", 0.91,
                Map.of("title", "产品手册"), EvidenceRecord.Status.SUCCEEDED, java.time.Instant.now(), 12));

        var answer = new EvidencePolicy().evaluate("检索回答", trace, "execution-1");

        assertThat(trace.toolEvidence()).isEmpty();
        assertThat(trace.retrievalSources()).singleElement().satisfies(source -> {
            assertThat(source.documentId()).isEqualTo("doc-1");
            assertThat(source.chunkId()).isEqualTo("chunk-2");
        });
        assertThat(answer.evidenceStatus()).isEqualTo(AnswerEvidenceStatus.RETRIEVAL_SOURCE_AVAILABLE);
        assertThat(answer.evidence()).singleElement().isInstanceOf(RetrievalSource.class);
        assertThat(new StrictEvidencePolicy().allowStream(trace)).isTrue();
        assertThat(new StrictEvidencePolicy().evaluate("回答", trace, "execution-1").evidenceStatus())
            .isEqualTo(AnswerEvidenceStatus.RETRIEVAL_SOURCE_AVAILABLE);
    }

    @Test
    void mixedAndFailedSourcesHaveDistinctSemantics() {
        var trace = new EvidenceTrace();
        var time = java.time.Instant.now();
        trace.add(new RetrievalSource("test", "doc", null, null, null, null, Map.of(), EvidenceRecord.Status.FAILED,
                time, 0));
        assertThat(new EvidencePolicy().evaluate("回答", trace, "id").evidenceStatus())
            .isEqualTo(AnswerEvidenceStatus.NO_SOURCE);
        assertThat(new StrictEvidencePolicy().allowStream(trace)).isFalse();
        trace.add(new RetrievalSource("test", "doc", null, null, null, null, Map.of(), EvidenceRecord.Status.SUCCEEDED,
                time, 0));
        trace.add(new ToolEvidence("query", ToolEvidence.CALLBACK_SOURCE, Map.of(), "result",
                EvidenceRecord.Status.SUCCEEDED, time, 0));
        assertThat(new EvidencePolicy().evaluate("回答", trace, "id").evidenceStatus())
            .isEqualTo(AnswerEvidenceStatus.MULTIPLE_SOURCE_TYPES);
        var snapshot = trace.snapshot();
        trace.add(new ToolEvidence("query", ToolEvidence.CALLBACK_SOURCE, Map.of(), "result",
                EvidenceRecord.Status.SUCCEEDED, time, 0));
        assertThat(snapshot).hasSize(3);
    }

    @Test
    void defaultPolicyAllowsUnverifiedTextAndStrictPolicyIsExplicit() {
        var model = mock(org.springframework.ai.chat.model.ChatModel.class);
        var response = new org.springframework.ai.chat.model.ChatResponse(
                List.of(new org.springframework.ai.chat.model.Generation(
                        new org.springframework.ai.chat.messages.AssistantMessage("普通问候"))));
        when(model.call(any(org.springframework.ai.chat.prompt.Prompt.class))).thenReturn(response);
        when(model.stream(any(org.springframework.ai.chat.prompt.Prompt.class))).thenReturn(Flux.just(response));
        var properties = new AgentProperties(2000, 32000, "", Duration.ofMinutes(3), Duration.ofSeconds(5),
                Duration.ofSeconds(5));
        for (EvidencePolicy policy : List.of(new EvidencePolicy(), new StrictEvidencePolicy())) {
            var executor = new AgentRequestExecutor(ignored -> List.of(), new ObjectMapper(), properties,
                    ObservationRegistry.NOOP);
            var agent = new AgentClientFactory(executor, properties)
                .create(AgentDefinition.builder("test", ChatClient.builder(model).build())
                    .toolResolver(ignored -> List.of())
                    .evidencePolicy(policy)
                    .build());
            var sync = agent.answer(AgentRequest.builder("你好").build());
            var stream = agent.answerStream(AgentRequest.builder("你好").build())
                .collectList()
                .block(Duration.ofSeconds(5));
            if (policy instanceof StrictEvidencePolicy) {
                assertThat(sync.evidenceStatus()).isEqualTo(AnswerEvidenceStatus.BLOCKED);
                assertThat(stream).hasSize(2).noneMatch(event -> event instanceof AgentStreamEvent.Delta);
            }
            else {
                assertThat(sync.answer()).isEqualTo("普通问候");
                assertThat(sync.evidenceStatus()).isEqualTo(AnswerEvidenceStatus.NO_SOURCE);
                assertThat(stream).hasSize(3);
                assertThat(stream.get(1)).isInstanceOfSatisfying(AgentStreamEvent.Delta.class,
                        delta -> assertThat(delta.text()).isEqualTo("普通问候"));
                assertThat(stream.getLast()).isInstanceOfSatisfying(AgentStreamEvent.Complete.class,
                        complete -> assertThat(complete.result().answer()).isEqualTo("普通问候"));
            }
        }
    }

    @Test
    void customPolicyCanRejectSuccessfulEvidenceInSyncAndStreaming() {
        var model = mock(org.springframework.ai.chat.model.ChatModel.class);
        var client = ChatClient.builder(model).build();
        var tool = mock(ToolCallback.class);
        when(tool.getToolDefinition())
            .thenReturn(ToolDefinition.builder().name("test.query").description("查询").inputSchema("{}").build());
        when(tool.call("{}")).thenReturn("{}");
        java.util.function.Function<org.springframework.ai.chat.prompt.Prompt, org.springframework.ai.chat.model.ChatResponse> invoke = prompt -> {
            var options = (org.springframework.ai.model.tool.ToolCallingChatOptions) prompt.getOptions();
            options.getToolCallbacks().getFirst().call("{}");
            return new org.springframework.ai.chat.model.ChatResponse(
                    List.of(new org.springframework.ai.chat.model.Generation(
                            new org.springframework.ai.chat.messages.AssistantMessage("模型摘要"))));
        };
        when(model.call(any(org.springframework.ai.chat.prompt.Prompt.class)))
            .thenAnswer(invocation -> invoke.apply(invocation.getArgument(0)));
        when(model.stream(any(org.springframework.ai.chat.prompt.Prompt.class)))
            .thenAnswer(invocation -> Flux.just(invoke.apply(invocation.getArgument(0))));
        var policy = new EvidencePolicy() {
            @Override
            public AgentClient.Answer evaluate(String answer, EvidenceTrace trace, String executionId) {
                assertThat(trace.hasSuccessfulToolEvidence()).isTrue();
                return new AgentClient.Answer("审核拦截", AnswerEvidenceStatus.BLOCKED, "业务审核", trace.snapshot(),
                        executionId);
            }
        };
        var properties = new AgentProperties(2000, 32000, "测试", Duration.ofMinutes(3), Duration.ofSeconds(5),
                Duration.ofSeconds(5));
        var executor = new AgentRequestExecutor(ignored -> List.of(tool), new ObjectMapper(), properties,
                ObservationRegistry.NOOP);
        var agent = new AgentClientFactory(executor, properties).create(AgentDefinition.builder("test", client)
            .toolResolver(ignored -> List.of(tool))
            .evidencePolicy(policy)
            .build());
        var sync = agent.answer(AgentRequest.builder("查询").build());
        var chunks = agent.answerStream(AgentRequest.builder("查询").build()).collectList().block(Duration.ofSeconds(5));
        for (var answer : List.of(sync, ((AgentStreamEvent.Complete) chunks.getLast()).result())) {
            assertThat(answer.answer()).isEqualTo("审核拦截");
            assertThat(answer.evidenceStatus()).isEqualTo(AnswerEvidenceStatus.BLOCKED);
            assertThat(answer.notice()).isEqualTo("业务审核");
            assertThat(answer.evidence()).hasSize(1);
            assertThat(answer.executionId()).isNotBlank();
        }
    }

}
