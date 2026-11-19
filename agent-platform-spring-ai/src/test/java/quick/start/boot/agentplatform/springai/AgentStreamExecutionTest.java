package quick.start.boot.agentplatform.springai;

import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.function.FunctionToolCallback;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import reactor.core.publisher.Flux;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AgentStreamExecutionTest {

    @Test
    void cancellationRejectsNewEntriesAndWaitsForAnAlreadyRunningTool() throws Exception {
        var entered = new CompletableFuture<Void>();
        var release = new CompletableFuture<Void>();
        var wrapped = new CompletableFuture<ToolCallback>();
        var tool = FunctionToolCallback.builder("update", (Input input) -> {
            entered.complete(null);
            release.join();
            return "saved";
        }).description("Update task").inputType(Input.class).build();
        var client = client(new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                var callback = ((ToolCallingChatOptions) prompt.getOptions()).getToolCallbacks().getFirst();
                wrapped.complete(callback);
                callback.call("{\"value\":\"ok\"}");
                return response();
            }

            @Override
            public Flux<ChatResponse> stream(Prompt prompt) {
                return Flux.defer(() -> Flux.just(call(prompt)));
            }
        }, List.of(tool));
        var execution = client.streamExecution(AgentRequest.of("change the task"));
        var drained = execution.toolsDrained().toFuture();
        var delivery = execution.events().subscribe(ignored -> {
        }, ignored -> {
        });
        try {
            entered.get(5, TimeUnit.SECONDS);
            delivery.dispose();
            assertThat(drained).isNotDone();
            assertThatThrownBy(() -> wrapped.join().call("{\"value\":\"late\"}"))
                .isInstanceOf(java.util.concurrent.CancellationException.class);
        }
        finally {
            delivery.dispose();
            release.complete(null);
        }
        drained.get(5, TimeUnit.SECONDS);
    }

    @Test
    void successfulExecutionIsLazyAndCannotBeStartedAgain() throws Exception {
        var invoked = new CompletableFuture<Void>();
        var client = client(new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                assertThat(invoked.complete(null)).isTrue();
                return response();
            }

            @Override
            public Flux<ChatResponse> stream(Prompt prompt) {
                return Flux.defer(() -> Flux.just(call(prompt)));
            }
        }, List.of());
        var execution = client.streamExecution(AgentRequest.of("answer"));
        var drained = execution.toolsDrained().toFuture();
        assertThat(invoked).isNotDone();
        assertThat(drained).isNotDone();
        assertThat(execution.events().blockLast(Duration.ofSeconds(5))).isInstanceOf(AgentStreamEvent.Complete.class);
        drained.get(5, TimeUnit.SECONDS);
        assertThatThrownBy(() -> execution.events().blockLast(Duration.ofSeconds(5)))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("one subscription");
    }

    @Test
    void cancellingDuringLookupStillCompletesTheToolSignal() throws Exception {
        var lookup = new CompletableFuture<Void>();
        var release = new CompletableFuture<Void>();
        var runtime = new AgentRuntime(id -> {
            lookup.complete(null);
            release.join();
            return Optional.empty();
        }, factory());
        var execution = runtime.streamExecution(AgentRequest.builder("answer").agentId("lookup").build());
        var delivery = execution.events().subscribe(ignored -> {
        }, ignored -> {
        });
        try {
            lookup.get(5, TimeUnit.SECONDS);
            delivery.dispose();
            execution.toolsDrained().toFuture().get(5, TimeUnit.SECONDS);
        }
        finally {
            delivery.dispose();
            release.complete(null);
        }
    }

    private static AgentClient client(ChatModel model, List<ToolCallback> tools) {
        var definition = AgentDefinition.builder("drain-test", ChatClient.builder(model).build())
            .toolResolver(ignored -> tools)
            .build();
        return factory().create(definition);
    }

    private static AgentClientFactory factory() {
        var timeout = Duration.ofSeconds(10);
        var properties = new AgentProperties(2000, 32000, "", timeout, timeout, timeout);
        var executor = new AgentRequestExecutor(ignored -> List.of(), new ObjectMapper(), properties,
                ObservationRegistry.NOOP);
        return new AgentClientFactory(executor, properties);
    }

    private static ChatResponse response() {
        return new ChatResponse(List.of(new Generation(new AssistantMessage("ok"))));
    }

    record Input(String value) {
    }

}
