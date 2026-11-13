package quick.start.boot.agentplatform.state;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.chat.messages.*;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import quick.start.boot.agentplatform.springai.context.ContextBudget;
import quick.start.boot.agentplatform.springai.context.ContextBudgetAdvisor;
import reactor.core.publisher.Flux;
import static org.assertj.core.api.Assertions.*;

class TaskStateAdvisorTest {

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void reloadsStateAfterAToolChangesItWithoutAccumulatingOldProjections(boolean streaming) {
        var state = new AtomicReference<>(new TaskSnapshot<>(0, "budget=1800"));
        var calls = new AtomicInteger();
        ToolCallback update = new ToolCallback() {
            public ToolDefinition getToolDefinition() {
                return ToolDefinition.builder().name("change").description("change state").inputSchema("{}").build();
            }

            public String call(String input) {
                throw new AssertionError("native ToolContext required");
            }

            public String call(String input, ToolContext context) {
                var slot = (TaskStateSlot) context.getContext().get(TaskStateAdvisor.STATE_CONTEXT_KEY);
                assertThat(slot.snapshot()).isEqualTo(state.get());
                state.set(new TaskSnapshot<>(1, "budget=2000"));
                return "changed";
            }
        };
        ChatModel model = new ChatModel() {
            public ChatResponse call(Prompt prompt) {
                int round = calls.incrementAndGet();
                assertThat(prompt.getInstructions()).filteredOn(SystemMessage.class::isInstance).hasSize(2);
                assertThat(prompt.getContents()).contains("base policy", round == 1 ? "budget=1800" : "budget=2000");
                if (round > 1)
                    assertThat(prompt.getContents()).doesNotContain("budget=1800");
                var options = (ToolCallingChatOptions) prompt.getOptions();
                var slot = (TaskStateSlot) options.getToolContext().get(TaskStateAdvisor.STATE_CONTEXT_KEY);
                assertThat(slot.snapshot()).isEqualTo(state.get());
                assertThat(prompt.getContents()).doesNotContain("private-credential");
                return response(round == 1 ? AssistantMessage.builder()
                    .content("")
                    .toolCalls(List.of(new AssistantMessage.ToolCall("change-1", "function", "change", "{}")))
                    .build() : new AssistantMessage("done"));
            }

            public Flux<ChatResponse> stream(Prompt prompt) {
                return Flux.defer(() -> Flux.just(call(prompt)));
            }
        };
        var client = client(model).defaultSystem("base policy")
            .defaultAdvisors(new TaskStateAdvisor<>(state::get, TaskSnapshot::state))
            .build();
        var request = client.prompt()
            .user("change")
            .tools(update)
            .toolContext(Map.of("credential", "private-credential", TaskStateAdvisor.STATE_CONTEXT_KEY,
                    new TaskStateSlot()));
        String answer = streaming ? String.join("", request.stream().content().collectList().block())
                : request.call().content();
        assertThat(answer).contains("done");
        assertThat(calls).hasValue(2);
    }

    @Test
    void criticalStateSurvivesHistoryEvictionAndItsProjectionIsBudgeted() {
        var memory = MessageWindowChatMemory.builder().maxMessages(4).build();
        memory.add("chat", new UserMessage("old constraint must not be relied on"));
        for (int index = 0; index < 100; index++)
            memory.add("chat", List.of(new UserMessage("filler"), new AssistantMessage("ok")));
        ChatModel model = prompt -> {
            assertThat(prompt.getContents()).contains("budget=1800").doesNotContain("old constraint");
            return response(new AssistantMessage("done"));
        };
        var client = client(model)
            .defaultAdvisors(MessageChatMemoryAdvisor.builder(memory).build(),
                    new TaskStateAdvisor<>(() -> new TaskSnapshot<>(0, "budget=1800"), TaskSnapshot::state))
            .build();
        assertThat(client.prompt()
            .user("book")
            .toolContext(Map.of(TaskStateAdvisor.STATE_CONTEXT_KEY, new TaskStateSlot()))
            .advisors(spec -> spec.param(ChatMemory.CONVERSATION_ID, "chat"))
            .call()
            .content()).isEqualTo("done");
        var oversized = client(model)
            .defaultAdvisors(new TaskStateAdvisor<>(() -> new TaskSnapshot<>(0, "x".repeat(3000)), TaskSnapshot::state))
            .build();
        assertThatThrownBy(() -> oversized.prompt()
            .user("book")
            .toolContext(Map.of(TaskStateAdvisor.STATE_CONTEXT_KEY, new TaskStateSlot()))
            .call()
            .content()).hasMessageContaining("context budget exceeded");
    }

    private ChatClient.Builder client(ChatModel model) {
        return ChatClient.builder(withToolOptions(model))
            .defaultOptions(ToolCallingChatOptions.builder().maxTokens(100))
            .defaultAdvisors(ToolCallingAdvisor.builder().build(), new ContextBudgetAdvisor(
                    new ContextBudget(2000, 100, 100), prompt -> prompt.getContents().length()));
    }

    private ChatModel withToolOptions(ChatModel delegate) {
        return new ChatModel() {
            public ToolCallingChatOptions getOptions() {
                return ToolCallingChatOptions.builder().build();
            }

            public ChatResponse call(Prompt prompt) {
                return delegate.call(prompt);
            }

            public Flux<ChatResponse> stream(Prompt prompt) {
                return delegate.stream(prompt);
            }
        };
    }

    private static ChatResponse response(AssistantMessage message) {
        return new ChatResponse(List.of(new Generation(message)));
    }

}
