package quick.start.boot.agentplatform.state;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import javax.imageio.ImageIO;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import quick.start.boot.agentplatform.springai.AgentClientFactory;
import quick.start.boot.agentplatform.springai.AgentRequestExecutor;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import quick.start.boot.agentplatform.springai.context.ContextBudget;
import quick.start.boot.agentplatform.springai.context.ContextBudgetAdvisor;
import tools.jackson.databind.ObjectMapper;

class TaskAgentSupportRequestTest {

    private static final TaskKey FIRST = new TaskKey("tenant", "subject", "first-task");

    private static final TaskKey SECOND = new TaskKey("tenant", "subject", "second-task");

    @Test
    void managedMemoryAndPersistentHistoryAreDistinctAndTaskScoped() {
        var support = TaskAgentSupport.withMemory(store(), TaskSnapshot::state, "repair",
                org.springframework.ai.chat.memory.MessageWindowChatMemory.builder().build());
        var first = support.request(FIRST, "chat", "q");
        assertThat(first.memoryConversationId()).hasSize(36)
            .isNotEqualTo(support.request(SECOND, "chat", "q").memoryConversationId())
            .isNotEqualTo(support.request(FIRST, "q").memoryConversationId());
        var turn = java.util.UUID.randomUUID();
        assertThatThrownBy(() -> support.persistentRequest(FIRST, "chat", turn, "q"))
            .isInstanceOf(IllegalStateException.class);
        var tasks = TaskAgentSupport.of(store(), TaskSnapshot::state);
        assertThatThrownBy(tasks::memory).isInstanceOf(IllegalStateException.class);
        var request = tasks.persistentRequest(FIRST, "chat", turn, "q");
        assertThat(request.turnId()).isEqualTo(turn);
        assertThat(request.metadata().conversationId()).isEqualTo(TaskAgentSupport.historyId(FIRST, "chat"));
        assertThatThrownBy(() -> tasks.persistentRequest(FIRST, " ", turn, "q"))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void operationRejectsArgumentsTrailingTokensAndUntrustedCallsBeforeSideEffects() {
        var tasks = TaskAgentSupport.of(store(), TaskSnapshot::state);
        var tool = TaskOperationTool.create("submit", "submit", tasks, (owner, version) -> {
            throw new AssertionError("unexpected submit");
        }, TaskSnapshot::state, 100);
        for (var input : List.of("{}", "{} {}", "{\"version\":1}", "[]", "null", "{")) {
            assertThatThrownBy(() -> tool.call(input)).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void sharedSupportBuildsOwnerScopedRequestsAndMemoryNamespaces() {
        var support = TaskAgentSupport.of(store(), snapshot -> snapshot.state());

        var first = support.request(FIRST, "book a flight to Beijing");
        var firstConversation = support.request(FIRST, "browser-session", "continue booking");
        var sameConversation = support.request(FIRST, "browser-session", "continue booking");
        var secondOwner = support.request(SECOND, "browser-session", "continue booking");

        assertThat(first.metadata().tenantId()).isEqualTo(FIRST.tenant());
        assertThat(first.metadata().subjectId()).isEqualTo(FIRST.subject());
        assertThat(first.metadata().conversationId()).isNull();
        assertThat(firstConversation.metadata().conversationId()).isEqualTo("browser-session");
        assertThat(first.memoryConversationId()).isNotBlank();
        assertThat(firstConversation.memoryConversationId()).isEqualTo(sameConversation.memoryConversationId());
        assertThat(firstConversation.memoryConversationId()).isNotEqualTo(secondOwner.memoryConversationId());
        assertThat(first.memoryConversationId()).isNotEqualTo(firstConversation.memoryConversationId());
    }

    @Test
    void imagePreservesTheTaskRequestAndTheModelReceivesTheImageWithItsState() throws IOException {
        var support = TaskAgentSupport.of(store(), TaskSnapshot::state);
        var base = support.request(FIRST, "describe the attachment");
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB), "png", bytes);
        var request = base.withImage(bytes.toByteArray());
        assertThat(request.metadata()).isEqualTo(base.metadata());
        assertThat(request.memoryConversationId()).isEqualTo(base.memoryConversationId());

        ChatModel model = new ChatModel() {
            @Override
            public ToolCallingChatOptions getOptions() {
                return ToolCallingChatOptions.builder().build();
            }

            @Override
            public ChatResponse call(Prompt prompt) {
                assertThat(prompt.getUserMessage().getText()).isEqualTo("describe the attachment");
                assertThat(prompt.getContents()).contains(FIRST.taskId()).doesNotContain(SECOND.taskId());
                assertThat(prompt.getUserMessage().getMedia()).hasSize(1);
                return new ChatResponse(List.of(new Generation(new AssistantMessage("ok"))));
            }
        };
        var budget = new ContextBudgetAdvisor(new ContextBudget(4096, 100, 100), prompt -> 200);
        var builder = ChatClient.builder(model).defaultOptions(ToolCallingChatOptions.builder().maxTokens(100));
        var timeout = Duration.ofSeconds(5);
        var properties = new AgentProperties(2000, 32000, "", timeout, timeout, timeout);
        var executor = new AgentRequestExecutor(ignored -> List.of(), new ObjectMapper(), properties,
                ObservationRegistry.NOOP);
        var agent = new AgentClientFactory(executor, properties).builder("task-vision", builder)
            .context(budget, support.stateSource())
            .build();

        assertThat(agent.answer(request).answer()).isEqualTo("ok");
    }

    private TaskStateStore<String> store() {
        return new TaskStateStore<>() {
            @Override
            public TaskSnapshot<String> create(TaskKey key, String state) {
                throw new UnsupportedOperationException();
            }

            @Override
            public TaskSnapshot<String> load(TaskKey key) {
                return new TaskSnapshot<>(0, key.taskId());
            }

            @Override
            public TaskSnapshot<String> save(TaskKey key, StateUpdate<String> update) {
                throw new UnsupportedOperationException();
            }
        };
    }

}
