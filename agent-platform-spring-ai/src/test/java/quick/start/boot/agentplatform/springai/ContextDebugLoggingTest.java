package quick.start.boot.agentplatform.springai;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.document.Document;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.rag.Query;
import org.springframework.ai.tool.ToolCallback;
import quick.start.boot.agentplatform.core.EvidenceRecord;
import quick.start.boot.agentplatform.core.RetrievalSource;
import quick.start.boot.agentplatform.springai.context.ContextAssemblyAdvisor;
import quick.start.boot.agentplatform.springai.context.ContextBudget;
import quick.start.boot.agentplatform.springai.context.ContextBudgetAdvisor;
import quick.start.boot.agentplatform.springai.context.ContextSectionSource;
import reactor.core.publisher.Flux;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ContextDebugLoggingTest {

    private final Logger logger = (Logger) LoggerFactory.getLogger("quick.start.boot.agentplatform.springai");

    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();

    private Level previousLevel;

    private boolean previousAdditive;

    @BeforeEach
    void capture() {
        previousLevel = logger.getLevel();
        previousAdditive = logger.isAdditive();
        logger.setLevel(Level.DEBUG);
        logger.setAdditive(false);
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void restore() {
        logger.detachAppender(appender);
        appender.stop();
        logger.setLevel(previousLevel);
        logger.setAdditive(previousAdditive);
    }

    @ParameterizedTest
    @CsvSource({ "false,false", "false,true", "true,false", "true,true" })
    void correlatesAssemblyAndTrimmingWithoutLoggingContent(boolean streaming, boolean contextInOptions) {
        var execution = execution();
        var modelInput = new AtomicReference<Prompt>();
        var model = model(modelInput);
        var options = ToolCallingChatOptions.builder().maxTokens(10);
        var client = ChatClient.builder(model)
            .defaultOptions(options)
            .defaultAdvisors(ContextAssemblyAdvisor.managedPipeline(budget(),
                    List.of(ContextSectionSource.of("state", () -> "private-required"),
                            ContextSectionSource.of("profile\nFORGED", () -> "private-optional".repeat(8))
                                .omittableUnderBudget(1),
                            ContextSectionSource.optional("missing", Optional::empty))))
            .build();
        var request = client.prompt().user("private-question");
        if (contextInOptions)
            request.advisors(new ManagedToolsAdvisor(new ToolCallback[0],
                    Map.of(AgentRequestContext.ADVISOR_CONTEXT_KEY, execution), advisors -> {
                    }));
        else
            request.advisors(spec -> spec.param(AgentRequestContext.ADVISOR_CONTEXT_KEY, execution));

        String answer = streaming ? request.stream().content().blockLast() : request.call().content();

        assertThat(answer).isEqualTo("done");
        assertThat(modelInput.get().getContents()).contains("private-required").doesNotContain("private-optional");
        assertThat(logs())
            .contains("agent.context.section.loaded", "sectionId=profile_FORGED", "agent.context.section.skipped",
                    "agent.context.budget.omit", "accepted=true", "executionId=context-log-test")
            .doesNotContain("private-required", "private-optional", "private-question", "\nFORGED");
        assertThat(appender.list).allSatisfy(event -> assertThat(event.getThrowableProxy()).isNull());
    }

    @Test
    void keepsSourceFailureAndBudgetRejectionPrivateForUnmanagedClients() {
        var modelInput = new AtomicReference<Prompt>();
        var failure = new IllegalStateException("private-source-error");
        var failing = ChatClient.builder(model(modelInput))
            .defaultAdvisors(
                    ContextAssemblyAdvisor.managedPipeline(budget(), List.of(ContextSectionSource.of("source", () -> {
                        throw failure;
                    }))))
            .build();

        assertThatThrownBy(() -> failing.prompt().user("private-question").call().content()).isSameAs(failure);
        var oversized = ChatClient.builder(model(modelInput))
            .defaultOptions(ToolCallingChatOptions.builder().maxTokens(10))
            .defaultAdvisors(ContextAssemblyAdvisor.managedPipeline(budget(),
                    List.of(ContextSectionSource.of("state", () -> "private-state".repeat(20)))))
            .build();
        assertThatThrownBy(() -> oversized.prompt().user("private-question").call().content())
            .hasMessageContaining("context budget exceeded");

        assertThat(modelInput).hasNullValue();
        assertThat(logs())
            .contains("agent.context.section.failed", "errorType=java.lang.IllegalStateException", "accepted=false",
                    "executionId=unmanaged")
            .doesNotContain("private-source-error", "private-state", "private-question");
    }

    @Test
    void recordsRagCountsWithoutExportingDocumentsOrSourceMetadata() {
        var execution = execution();
        var augmenter = new RetrievalEvidenceQueryAugmenter((query, documents) -> query,
                document -> new RetrievalSource("retriever", "private-source", "private-document", "private-chunk",
                        "private-kb", null, Map.of("secret", "private-metadata"), EvidenceRecord.Status.SUCCEEDED,
                        Instant.now(), 0));
        var query = new Query("private-query", List.of(), Map.of(AgentRequestContext.ADVISOR_CONTEXT_KEY, execution));

        augmenter.augment(query, List.of(new Document("private-document-content")));

        assertThat(execution.evidence()).hasSize(1);
        assertThat(logs())
            .contains("agent.rag.evidence.recorded", "executionId=context-log-test", "documentCount=1", "sourceCount=1")
            .doesNotContain("private-");
    }

    private AgentRequestContext execution() {
        return new AgentRequestContext("context-log-test", ignored -> List.of(), new ObjectMapper());
    }

    private ContextBudgetAdvisor budget() {
        return new ContextBudgetAdvisor(new ContextBudget(100, 10, 10),
                prompt -> prompt.getInstructions().stream().mapToLong(message -> message.getText().length()).sum());
    }

    private ChatModel model(AtomicReference<Prompt> input) {
        return new ChatModel() {
            public ChatResponse call(Prompt prompt) {
                input.set(prompt);
                return new ChatResponse(List.of(new Generation(new AssistantMessage("done"))));
            }

            public Flux<ChatResponse> stream(Prompt prompt) {
                return Flux.just(call(prompt));
            }
        };
    }

    private String logs() {
        return String.join("\n", appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
    }

}
