package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.springai.*;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import tools.jackson.databind.ObjectMapper;
import io.micrometer.observation.ObservationRegistry;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import reactor.core.publisher.Flux;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class PreparedProviderOptionsTest {

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void explicitProviderCopierKeepsModelFieldsAndIsolatesRepeatedExecutions(boolean stream) {
        var builder = OllamaChatOptions.builder().model("prepared-model").temperature(0.2).numCtx(4096);
        var source = builder.build();
        var result = AgentPreparationResult.builder().options(source, value -> value.mutate().build()).build();
        builder.model("changed source");
        assertThat(result.options().mutate().model("changed returned copy").build().getModel())
            .isEqualTo("changed returned copy");
        var seen = new CopyOnWriteArrayList<Prompt>();
        var model = TestChatModels.create();
        when(model.getOptions()).thenReturn(OllamaChatOptions.builder().build());
        java.util.function.Function<Prompt, ChatResponse> response = prompt -> {
            seen.add(prompt);
            assertThat(prompt.getOptions()).isInstanceOfSatisfying(OllamaChatOptions.class, options -> {
                assertThat(options.getModel()).isEqualTo("prepared-model");
                assertThat(options.getNumCtx()).isEqualTo(4096);
                assertThat(options.getTemperature()).isEqualTo(0.2);
                assertThat(options.mutate().model("changed during execution").build().getModel())
                    .isEqualTo("changed during execution");
            });
            return new ChatResponse(List.of(new Generation(new AssistantMessage("ok"))));
        };
        when(model.call(any(Prompt.class))).thenAnswer(call -> response.apply(call.getArgument(0)));
        when(model.stream(any(Prompt.class))).thenAnswer(call -> Flux.just(response.apply(call.getArgument(0))));
        var properties = new AgentProperties(2000, 32000, "", Duration.ofSeconds(5), Duration.ofSeconds(5),
                Duration.ofSeconds(5));
        var executor = new AgentRequestExecutor(input -> List.of(), new ObjectMapper(), properties,
                ObservationRegistry.NOOP);
        var agent = new AgentClientFactory(executor, properties)
            .create(AgentDefinition.builder("ollama", ChatClient.builder(model).build()).build());
        var request = AgentRequest.builder("question").prepare((input, context) -> result).build();
        if (stream) {
            var responses = agent.chatResponseStream(request);
            responses.blockLast(Duration.ofSeconds(5));
            responses.blockLast(Duration.ofSeconds(5));
        }
        else {
            agent.chatResponse(request);
            agent.chatResponse(request);
        }
        assertThat(seen).hasSize(2);
        assertThat(result.options().getModel()).isEqualTo("prepared-model");
    }

    @Test
    void explicitCopierCannotReturnSharedNullOrToolBearingOptions() {
        var source = OllamaChatOptions.builder().model("model").build();
        assertThatIllegalArgumentException()
            .isThrownBy(() -> AgentPreparationResult.builder().options(source, value -> value).build());
        assertThatNullPointerException()
            .isThrownBy(() -> AgentPreparationResult.builder().options(source, value -> null).build());
        var armed = OllamaChatOptions.builder()
            .toolCallbacks(org.mockito.Mockito.mock(org.springframework.ai.tool.ToolCallback.class))
            .build();
        assertThatIllegalArgumentException()
            .isThrownBy(() -> AgentPreparationResult.builder().options(armed, value -> value.mutate().build()).build());
        assertThatIllegalArgumentException().isThrownBy(() -> AgentPreparationResult.builder().options(source).build());
        org.springframework.ai.chat.prompt.ChatOptions standard = org.springframework.ai.chat.prompt.ChatOptions
            .builder()
            .build();
        assertThatIllegalArgumentException().isThrownBy(
                () -> AgentPreparationResult.builder().options(standard, value -> source.mutate().build()).build());
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void providerOptionsSurviveUntilTheActualOllamaHttpRequest(boolean stream) throws Exception {
        var json = new ObjectMapper();
        var captured = new CopyOnWriteArrayList<tools.jackson.databind.JsonNode>();
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/chat", exchange -> {
            captured.add(json.readTree(exchange.getRequestBody()));
            byte[] body = "{\"model\":\"prepared\",\"created_at\":\"2026-01-01T00:00:00Z\",\"message\":{\"role\":\"assistant\",\"content\":\"ok\"},\"done\":true}\n"
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", stream ? "application/x-ndjson" : "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (var output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        server.start();
        try {
            var api = org.springframework.ai.ollama.api.OllamaApi.builder()
                .baseUrl("http://127.0.0.1:" + server.getAddress().getPort())
                .build();
            var model = org.springframework.ai.ollama.OllamaChatModel.builder()
                .ollamaApi(api)
                .options(OllamaChatOptions.builder().model("default").build())
                .build();
            var properties = new AgentProperties(2000, 32000, "", Duration.ofSeconds(5), Duration.ofSeconds(5),
                    Duration.ofSeconds(5));
            var executor = new AgentRequestExecutor(input -> List.of(), json, properties, ObservationRegistry.NOOP);
            var agent = new AgentClientFactory(executor, properties)
                .create(AgentDefinition.builder("ollama", ChatClient.builder(model).build()).build());
            var options = OllamaChatOptions.builder().model("prepared").numCtx(4096).temperature(0.2).build();
            var prepared = AgentPreparationResult.builder().options(options, value -> value.mutate().build()).build();
            var request = AgentRequest.builder("question").prepare((input, context) -> prepared).build();
            for (int i = 0; i < 2; i++) {
                if (stream)
                    assertThat(agent.chatResponseStream(request)
                        .blockLast(Duration.ofSeconds(5))
                        .chatResponse()
                        .getResult()
                        .getOutput()
                        .getText()).isEqualTo("ok");
                else
                    assertThat(agent.chatResponse(request).chatResponse().getResult().getOutput().getText())
                        .isEqualTo("ok");
            }
            assertThat(captured).hasSize(2).allSatisfy(body -> {
                assertThat(body.path("model").asString()).isEqualTo("prepared");
                assertThat(body.path("options").path("num_ctx").asInt()).isEqualTo(4096);
                assertThat(body.path("options").path("temperature").asDouble()).isEqualTo(0.2);
                assertThat(body.path("stream").asBoolean()).isEqualTo(stream);
            });
        }
        finally {
            server.stop(0);
        }
    }

}
