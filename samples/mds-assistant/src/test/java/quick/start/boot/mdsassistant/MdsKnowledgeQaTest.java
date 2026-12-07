package quick.start.boot.mdsassistant;

import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.document.Document;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import quick.start.boot.agentplatform.springai.AgentClientFactory;
import quick.start.boot.agentplatform.springai.AgentRequestExecutor;
import quick.start.boot.agentplatform.springai.AgentToolResolver;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import quick.start.boot.agentplatform.springai.rag.ResilientDocumentPostProcessor;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MdsKnowledgeQaTest {

    private static final MdsKnowledgeRetriever.Reader ALICE = new MdsKnowledgeRetriever.Reader("issuer-a", "alice");

    @Test
    void returnsGroundedAnswerWithPublicReferencesAndPassesCallerIdentity() {
        var seenReader = new AtomicReference<MdsKnowledgeRetriever.Reader>();
        var doc = Document.builder()
            .id("chunk-1")
            .text("[Equipment > 异常处理]\n机台状态异常时禁止进账，返回 EQP-ERR-01。")
            .score(0.92)
            .metadata(Map.of("source", "mes-sdd-v2.4", "headingPath", "Equipment > 异常处理", "tenant_key", "secret-t",
                    "audience_key", "secret-a"))
            .build();
        MdsKnowledgeRetriever retriever = (reader, question) -> {
            seenReader.set(reader);
            return List.of(doc);
        };
        var calls = new AtomicInteger();
        ChatModel model = prompt -> {
            calls.incrementAndGet();
            assertThat(prompt.getContents()).contains("[1]", "Equipment > 异常处理", "EQP-ERR-01");
            return new ChatResponse(List.of(new Generation(
                    new AssistantMessage(MdsKnowledgeQaTest.grounded("机台状态异常时禁止进账，返回 EQP-ERR-01 [1]。")))));
        };
        var qa = MdsKnowledgeQa.create(testFactory(), model, retriever, null, 8192);

        var outcome = qa.ask(ALICE, "Equipment 异常处理规则是什么？", List.of());

        assertThat(seenReader.get()).isEqualTo(ALICE);
        assertThat(calls).hasValue(1);
        assertThat(outcome).isInstanceOf(MdsKnowledgeQa.Outcome.Grounded.class);
        var grounded = (MdsKnowledgeQa.Outcome.Grounded) outcome;
        assertThat(grounded.answer()).contains("[1]");
        assertThat(grounded.references()).hasSize(1);
        assertThat(grounded.references().getFirst().citationIndex()).isEqualTo(1);
        assertThat(grounded.references().getFirst().sourceId()).isEqualTo("mes-sdd-v2.4");
        assertThat(grounded.references().getFirst().headingPath()).isEqualTo("Equipment > 异常处理");
        assertThat(grounded.references().getFirst().snippet()).contains("EQP-ERR-01").doesNotContain("secret-t");
    }

    @Test
    void refusesWithoutCallingModelWhenRetrievalIsEmpty() {
        var calls = new AtomicInteger();
        ChatModel model = prompt -> {
            calls.incrementAndGet();
            return new ChatResponse(
                    List.of(new Generation(new AssistantMessage(MdsKnowledgeQaTest.grounded("不应被调用")))));
        };
        var qa = MdsKnowledgeQa.create(testFactory(), model, (reader, q) -> List.of(), null, 8192);

        var outcome = qa.ask(ALICE, "文档中没有的财务报销流程是什么？", List.of());

        assertThat(calls).hasValue(0);
        assertThat(outcome).isInstanceOf(MdsKnowledgeQa.Outcome.Refused.class);
        var refused = (MdsKnowledgeQa.Outcome.Refused) outcome;
        assertThat(refused.code()).isEqualTo(MdsKnowledgeQa.NO_EVIDENCE_CODE);
    }

    @Test
    void refusesWithoutCallingModelWhenPostProcessorMinScoreFiltersAllDocuments() {
        var calls = new AtomicInteger();
        ChatModel model = prompt -> {
            calls.incrementAndGet();
            return new ChatResponse(
                    List.of(new Generation(new AssistantMessage(MdsKnowledgeQaTest.grounded("不应被调用")))));
        };
        var lowDoc = Document.builder()
            .id("low-1")
            .text("低相关噪音片段")
            .score(0.15)
            .metadata(Map.of("source", "mes-sdd", "headingPath", "简介"))
            .build();
        var rerankGuard = ResilientDocumentPostProcessor.builder().minScore(0.6).maxDocuments(5).build();
        var qa = MdsKnowledgeQa.create(testFactory(), model, (reader, q) -> List.of(lowDoc), rerankGuard, 8192);

        var outcome = qa.ask(ALICE, "完全无关的问题", List.of());

        assertThat(calls).hasValue(0);
        assertThat(outcome).isInstanceOf(MdsKnowledgeQa.Outcome.Refused.class);
        assertThat(((MdsKnowledgeQa.Outcome.Refused) outcome).code()).isEqualTo(MdsKnowledgeQa.NO_EVIDENCE_CODE);
    }

    @Test
    void throwsInvalidCitationExceptionWhenModelFabricatesOrOmitsCitations() {
        var doc = Document.builder()
            .id("chunk-1")
            .text("[Capability > 异常处理]\n能力组为空时拒绝绑定。")
            .score(0.9)
            .metadata(Map.of("source", "mes-sdd", "headingPath", "Capability > 异常处理"))
            .build();
        ChatModel fabricatedModel = prompt -> new ChatResponse(
                List.of(new Generation(new AssistantMessage(MdsKnowledgeQaTest.grounded("能力组为空时拒绝绑定 [1][9]。")))));
        var qaFabricated = MdsKnowledgeQa.create(testFactory(), fabricatedModel, (reader, q) -> List.of(doc), null,
                8192);

        assertThatThrownBy(() -> qaFabricated.ask(ALICE, "Capability 异常处理", List.of()))
            .isInstanceOf(MdsKnowledgeQa.InvalidCitationException.class);

        ChatModel uncitedModel = prompt -> new ChatResponse(
                List.of(new Generation(new AssistantMessage(MdsKnowledgeQaTest.grounded("能力组为空时拒绝绑定。")))));
        var qaUncited = MdsKnowledgeQa.create(testFactory(), uncitedModel, (reader, q) -> List.of(doc), null, 8192);

        assertThatThrownBy(() -> qaUncited.ask(ALICE, "Capability 异常处理", List.of()))
            .isInstanceOf(MdsKnowledgeQa.InvalidCitationException.class);
    }

    @Test
    void passesRecentHistoryTurnsToKnowledgeModel() {
        var doc = Document.builder()
            .id("chunk-1")
            .text("[Equipment > 异常处理]\n返回 EQP-ERR-01。")
            .score(0.9)
            .metadata(Map.of("source", "mes-sdd", "headingPath", "Equipment > 异常处理"))
            .build();
        ChatModel model = prompt -> {
            assertThat(prompt.getContents()).contains("上一轮关于机台的问题", "上一轮回答");
            return new ChatResponse(
                    List.of(new Generation(new AssistantMessage(MdsKnowledgeQaTest.grounded("返回 EQP-ERR-01 [1]。")))));
        };
        var qa = MdsKnowledgeQa.create(testFactory(), model, (reader, q) -> List.of(doc), null, 8192);
        var history = List.of(new JdbcMdsConversationStore.Turn("上一轮关于机台的问题", "上一轮回答", Instant.now()));

        var outcome = qa.ask(ALICE, "它的错误码是什么？", history);

        assertThat(outcome).isInstanceOf(MdsKnowledgeQa.Outcome.Grounded.class);
    }

    @Test
    void preservesOllamaModelOptionsAndSetsBudgetOutputLimit() {
        var doc = Document.builder()
            .id("chunk-1")
            .text("[Equipment > 异常处理]\n返回 EQP-ERR-01。")
            .score(0.9)
            .metadata(Map.of("source", "mes-sdd", "headingPath", "Equipment > 异常处理"))
            .build();
        var seenOptions = new AtomicReference<ChatOptions>();
        ChatModel ollamaLikeModel = new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                seenOptions.set(prompt.getOptions());
                return new ChatResponse(List
                    .of(new Generation(new AssistantMessage(MdsKnowledgeQaTest.grounded("返回 EQP-ERR-01 [1]。")))));
            }

            @Override
            public ChatOptions getOptions() {
                return OllamaChatOptions.builder().model("qwen3:1.7b").temperature(0.0).build();
            }
        };
        var qa = MdsKnowledgeQa.create(testFactory(), ollamaLikeModel, (reader, q) -> List.of(doc), null, 8192);

        var outcome = qa.ask(ALICE, "错误码是什么？", List.of());

        assertThat(outcome).isInstanceOf(MdsKnowledgeQa.Outcome.Grounded.class);
        assertThat(seenOptions.get()).isInstanceOf(OllamaChatOptions.class);
        assertThat(seenOptions.get().getModel()).isEqualTo("qwen3:1.7b");
        assertThat(seenOptions.get().getMaxTokens()).isEqualTo(512);
        assertThat(((OllamaChatOptions) seenOptions.get()).getFormat()).isEqualTo(MdsKnowledgeAnswerProtocol.schema());
    }

    static AgentClientFactory testFactory() {
        var properties = new AgentProperties(2000, 32000, "", Duration.ofSeconds(30), Duration.ofSeconds(30),
                Duration.ofSeconds(30));
        var executor = new AgentRequestExecutor(request -> List.of(), new ObjectMapper(), properties,
                ObservationRegistry.NOOP);
        return new AgentClientFactory(executor, properties);
    }

    static String grounded(String answer) {
        return new tools.jackson.databind.json.JsonMapper()
            .writeValueAsString(Map.of("status", "GROUNDED", "answer", answer));
    }

}
