package quick.start.boot.agentplatform.state;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.*;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import quick.start.boot.agentplatform.springai.context.*;
import quick.start.boot.agentplatform.springai.*;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import tools.jackson.databind.ObjectMapper;
import io.micrometer.observation.ObservationRegistry;
import reactor.core.publisher.Flux;
import static org.assertj.core.api.Assertions.*;

class TaskAgentSupportTest {

    static final TaskKey KEY = new TaskKey("tenant", "user", "task");

    @Test
    void twoArgumentConfigurationInstallsStateProjectionWithoutExtraContextSources() {
        var snapshot = new AtomicReference<>(new TaskSnapshot<>(0, "budget=50"));
        TaskStateStore<String> store = new TaskStateStore<>() {
            public TaskSnapshot<String> create(TaskKey key, String state) {
                throw new UnsupportedOperationException();
            }

            public TaskSnapshot<String> load(TaskKey key) {
                assertThat(key).isEqualTo(KEY);
                return snapshot.get();
            }

            public TaskSnapshot<String> save(TaskKey key, StateUpdate<String> update) {
                throw new UnsupportedOperationException();
            }
        };
        var support = TaskAgentSupport.of(store, TaskSnapshot::state);
        ChatModel model = new ChatModel() {
            public ToolCallingChatOptions getOptions() {
                return ToolCallingChatOptions.builder().build();
            }

            public ChatResponse call(Prompt prompt) {
                assertThat(prompt.getContents()).contains("budget=50");
                return new ChatResponse(List.of(new Generation(new AssistantMessage("ok"))));
            }
        };
        var client = ChatClient.builder(model)
            .defaultOptions(ToolCallingChatOptions.builder().maxTokens(100))
            .defaultAdvisors(
                    ContextAssemblyAdvisor.managedPipeline(new ContextBudgetAdvisor(new ContextBudget(4096, 100, 100),
                            prompt -> prompt.getContents().length()), List.of(support.stateSource())))
            .build();
        var slot = new TaskStateSlot();
        var context = support.taskContext(KEY, "hello", slot);

        assertThat(client.prompt().user("hello").toolContext(context).call().content()).isEqualTo("ok");
        assertThat(support.observedSnapshot(new ToolContext(context), String.class)).isEqualTo(snapshot.get());
    }

    @Test
    void stateSourceComposesWithAgentClientFactoryBuilderWithoutDuplicateBudget() {
        var snapshot = new AtomicReference<>(new TaskSnapshot<>(0, "budget=75"));
        TaskStateStore<String> store = new TaskStateStore<>() {
            public TaskSnapshot<String> create(TaskKey key, String state) {
                throw new UnsupportedOperationException();
            }

            public TaskSnapshot<String> load(TaskKey key) {
                assertThat(key).isEqualTo(KEY);
                return snapshot.get();
            }

            public TaskSnapshot<String> save(TaskKey key, StateUpdate<String> update) {
                throw new UnsupportedOperationException();
            }
        };
        var support = TaskAgentSupport.of(store, TaskSnapshot::state);
        ChatModel model = new ChatModel() {
            public ToolCallingChatOptions getOptions() {
                return ToolCallingChatOptions.builder().build();
            }

            public ChatResponse call(Prompt prompt) {
                assertThat(prompt.getContents()).contains("budget=75", "extra=yes");
                return new ChatResponse(List.of(new Generation(new AssistantMessage("ok"))));
            }
        };
        var properties = new AgentProperties(2000, 32000, "", java.time.Duration.ofSeconds(5),
                java.time.Duration.ofSeconds(5), java.time.Duration.ofSeconds(5));
        var factory = new AgentClientFactory(new AgentRequestExecutor(ignored -> List.of(), new ObjectMapper(),
                properties, ObservationRegistry.NOOP), properties);
        var budget = new ContextBudgetAdvisor(new ContextBudget(4096, 100, 100), p -> p.getContents().length());
        var agent = factory
            .builder("task-builder",
                    ChatClient.builder(model).defaultOptions(ToolCallingChatOptions.builder().maxTokens(100)))
            .context(budget, support.stateSource(), ContextSectionSource.of("extra", () -> "extra=yes"))
            .build();

        assertThat(agent.answer(support.request(KEY, "hello")).answer()).isEqualTo("ok");
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void runtimeInstallsTheStateLoopAndEachRequestOrSubscriptionGetsItsOwnSlot(boolean stream) {
        var state = new AtomicReference<>(new TaskSnapshot<>(0, "budget=10"));
        var profileEdition = new AtomicInteger(1);
        var optionalContext = new AtomicReference<>("optional-state=present");
        TaskStateStore<String> store = new TaskStateStore<>() {
            public TaskSnapshot<String> create(TaskKey key, String value) {
                throw new UnsupportedOperationException();
            }

            public TaskSnapshot<String> load(TaskKey key) {
                assertThat(key).isEqualTo(KEY);
                return state.get();
            }

            public TaskSnapshot<String> save(TaskKey key, StateUpdate<String> update) {
                throw new UnsupportedOperationException();
            }
        };
        var support = TaskAgentSupport.of(store, TaskSnapshot::state);
        var slots = new java.util.ArrayList<Object>();
        var tool = new ToolCallback() {
            public ToolDefinition getToolDefinition() {
                return ToolDefinition.builder().name("change").description("change").inputSchema("{}").build();
            }

            public String call(String input) {
                throw new AssertionError("context required");
            }

            public String call(String input, ToolContext context) {
                assertThat(support.observedVersion(context)).isEqualTo(state.get().version());
                assertThat(support.observedSnapshot(context, String.class)).isEqualTo(state.get());
                assertThatThrownBy(() -> support.observedSnapshot(context, Integer.class))
                    .isInstanceOf(ClassCastException.class);
                slots.add(context.getContext().get(TaskStateAdvisor.STATE_CONTEXT_KEY));
                state.set(new TaskSnapshot<>(state.get().version() + 1, "budget=20"));
                profileEdition.incrementAndGet();
                optionalContext.set(null);
                return "changed";
            }
        };
        ChatModel model = new ChatModel() {
            public ToolCallingChatOptions getOptions() {
                return ToolCallingChatOptions.builder().build();
            }

            public ChatResponse call(Prompt prompt) {
                boolean changed = prompt.getInstructions().stream().anyMatch(ToolResponseMessage.class::isInstance);
                assertThat(prompt.getContents()).contains("profile-edition=" + profileEdition.get())
                    .contains("base-system-prompt")
                    .doesNotContain("task.owner", "tenant");
                if (optionalContext.get() == null)
                    assertThat(prompt.getContents()).doesNotContain("optional-state=present");
                else
                    assertThat(prompt.getContents()).contains("optional-state=present");
                if (changed)
                    assertThat(prompt.getContents()).contains("budget=20")
                        .doesNotContain("budget=10", "profile-edition=" + (profileEdition.get() - 1));
                else
                    assertThat(prompt.getContents()).contains(state.get().state());
                var output = changed ? new AssistantMessage("done")
                        : AssistantMessage.builder()
                            .content("")
                            .toolCalls(List.of(new AssistantMessage.ToolCall("change-1", "function", "change", "{}")))
                            .build();
                return new ChatResponse(List.of(new Generation(output)));
            }

            public Flux<ChatResponse> stream(Prompt prompt) {
                return Flux.defer(() -> Flux.just(call(prompt)));
            }
        };
        var builder = ChatClient.builder(model)
            .defaultSystem("base-system-prompt")
            .defaultOptions(ToolCallingChatOptions.builder().maxTokens(100));
        var properties = new AgentProperties(2000, 32000, "", java.time.Duration.ofSeconds(10),
                java.time.Duration.ofSeconds(5), java.time.Duration.ofSeconds(5));
        var agent = new AgentClientFactory(
                new AgentRequestExecutor(r -> List.of(), new ObjectMapper(), properties, ObservationRegistry.NOOP),
                properties)
            .builder("task", builder)
            .context(new ContextBudgetAdvisor(new ContextBudget(4096, 100, 100), p -> p.getContents().length()),
                    support.stateSource(),
                    ContextSectionSource.of("profile", () -> "profile-edition=" + profileEdition.get()),
                    ContextSectionSource.optional("optional-state",
                            () -> java.util.Optional.ofNullable(optionalContext.get())))
            .toolResolver(r -> List.of(tool))
            .build();
        var request = support.request(KEY, "change");
        assertThat(request.metadata().tenantId()).isEqualTo(KEY.tenant());
        assertThat(request.metadata().subjectId()).isEqualTo(KEY.subject());
        if (stream) {
            var response = agent.answerStream(request);
            response.collectList().block();
            response.collectList().block();
        }
        else {
            assertThat(agent.answer(request).answer()).isEqualTo("done");
            assertThat(agent.answer(request).answer()).isEqualTo("done");
        }
        assertThat(slots).hasSize(2);
        assertThat(slots.getFirst()).isNotSameAs(slots.getLast());
    }

    @Test
    void statePatchAccessBindsTheTrustedObservedVersionAndOwner() {
        var observed = new TaskSnapshot<>(3, new Transfer("PEK", 3000));
        var current = new AtomicReference<>(observed);
        TaskStateStore<Transfer> store = new TaskStateStore<>() {
            public TaskSnapshot<Transfer> create(TaskKey key, Transfer state) {
                throw new UnsupportedOperationException();
            }

            public TaskSnapshot<Transfer> load(TaskKey key) {
                assertThat(key).isEqualTo(KEY);
                return current.get();
            }

            public TaskSnapshot<Transfer> save(TaskKey key, StateUpdate<Transfer> update) {
                assertThat(key).isEqualTo(KEY);
                assertThat(update.expectedVersion()).isEqualTo(current.get().version());
                var saved = new TaskSnapshot<>(update.expectedVersion() + 1, update.state());
                current.set(saved);
                return saved;
            }
        };
        var support = TaskAgentSupport.of(store, snapshot -> snapshot.state().toString());
        TaskStatePatchAccess<Transfer, TransferPatch> access = support.statePatches(Transfer.class,
                (base, latest, patch) -> new TaskStatePatchResolution.Apply<>(
                        new Transfer(patch.destination(), latest.state().budget())));
        var slot = new TaskStateSlot();
        slot.refresh(observed);

        var result = access.apply(new ToolContext(support.taskContext(KEY, "change destination to CAN", slot)),
                new TransferPatch("CAN"));

        assertThat(result)
            .isEqualTo(new TaskStatePatchResult.Applied<>(new TaskSnapshot<>(4, new Transfer("CAN", 3000))));
    }

    @Test
    void missingForeignOrUninitializedContextIsRejected() {
        var support = TaskAgentSupport.of(new TaskStateStore<String>() {
            public TaskSnapshot<String> create(TaskKey k, String s) {
                throw new UnsupportedOperationException();
            }

            public TaskSnapshot<String> load(TaskKey k) {
                throw new UnsupportedOperationException();
            }

            public TaskSnapshot<String> save(TaskKey k, StateUpdate<String> u) {
                throw new UnsupportedOperationException();
            }
        }, TaskSnapshot::state);
        assertThatThrownBy(() -> support.observedVersion(new ToolContext(Map.of())))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> support.observedSnapshot(new ToolContext(Map.of()), String.class))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> support.observedVersion(null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> support.observedSnapshot(null, String.class))
            .isInstanceOf(IllegalArgumentException.class);
        var foreign = TaskAgentSupport.of(new TaskStateStore<String>() {
            public TaskSnapshot<String> create(TaskKey key, String value) {
                throw new UnsupportedOperationException();
            }

            public TaskSnapshot<String> load(TaskKey key) {
                throw new UnsupportedOperationException();
            }

            public TaskSnapshot<String> save(TaskKey key, StateUpdate<String> update) {
                throw new UnsupportedOperationException();
            }
        }, TaskSnapshot::state);
        assertThatThrownBy(() -> support
            .observedVersion(new ToolContext(foreign.taskContext(KEY, "foreign", new TaskStateSlot()))))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> support
            .observedVersion(new ToolContext(support.taskContext(KEY, "uninitialized", new TaskStateSlot()))))
            .isInstanceOf(IllegalStateException.class);
    }

    private record Transfer(String destination, int budget) {
    }

    private record TransferPatch(String destination) {
    }

}
