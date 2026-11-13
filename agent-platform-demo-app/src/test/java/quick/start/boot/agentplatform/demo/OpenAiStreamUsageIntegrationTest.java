package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.springai.AgentClientFactory;
import quick.start.boot.agentplatform.springai.AgentDefinition;
import quick.start.boot.agentplatform.springai.AgentPreparationResult;
import quick.start.boot.agentplatform.springai.AgentRequest;
import quick.start.boot.agentplatform.springai.AgentRequestExecutor;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.observation.ObservationRegistry;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.CallAdvisor;
import org.springframework.ai.chat.client.advisor.api.CallAdvisorChain;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisor;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisorChain;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.OpenAiChatOptions.StreamOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import reactor.core.publisher.Flux;

import static org.assertj.core.api.Assertions.assertThat;

class OpenAiStreamUsageIntegrationTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @ParameterizedTest
    @CsvSource({ "true,false,false,false", "true,false,true,false", "true,true,false,false", "true,true,true,false",
            "true,unset,false,false", "true,unset,true,false", "false,false,false,false", "false,false,true,false",
            "false,true,false,false", "false,true,true,false", "false,unset,false,false", "false,unset,true,false",
            "true,false,true,true", "true,true,false,true", "true,unset,false,true", "false,false,true,true" })
    void preparedUsageSurvivesNativeCopiesUntilHttpRequest(boolean streaming, String usage, boolean defaultUsage,
            boolean toolRoundtrip) throws Exception {
        var captured = new CopyOnWriteArrayList<JsonNode>();
        var calls = new AtomicInteger();
        var tool = new ToolCallback() {
            public ToolDefinition getToolDefinition() {
                return ToolDefinition.builder()
                    .name("lookup")
                    .description("lookup")
                    .inputSchema("{\"type\":\"object\"}")
                    .build();
            }

            public String call(String input) {
                calls.incrementAndGet();
                return "done";
            }
        };
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            var body = JSON.readTree(exchange.getRequestBody());
            captured.add(body);
            boolean stream = body.path("stream").asBoolean();
            var response = stream
                    ? """
                            data: {"id":"test","object":"chat.completion.chunk","created":1,"model":"test","choices":[{"index":0,"delta":{"role":"assistant","content":"answer"},"finish_reason":null}]}

                            data: {"id":"test","object":"chat.completion.chunk","created":1,"model":"test","choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}

                            data: [DONE]

                            """
                    : """
                            {"id":"test","object":"chat.completion","created":1,"model":"test","choices":[{"index":0,"message":{"role":"assistant","content":"answer"},"finish_reason":"stop"}]}
                            """;
            boolean hasToolResult = body.path("messages")
                .valueStream()
                .anyMatch(message -> "tool".equals(message.path("role").asString()));
            if (toolRoundtrip && !hasToolResult) {
                response = stream
                        ? """
                                data: {"id":"test","object":"chat.completion.chunk","created":1,"model":"test","choices":[{"index":0,"delta":{"role":"assistant","tool_calls":[{"index":0,"id":"call-1","type":"function","function":{"name":"lookup","arguments":"{}"}}]},"finish_reason":null}]}

                                data: {"id":"test","object":"chat.completion.chunk","created":1,"model":"test","choices":[{"index":0,"delta":{},"finish_reason":"tool_calls"}]}

                                data: [DONE]

                                """
                        : """
                                {"id":"test","object":"chat.completion","created":1,"model":"test","choices":[{"index":0,"message":{"role":"assistant","tool_calls":[{"id":"call-1","type":"function","function":{"name":"lookup","arguments":"{}"}}]},"finish_reason":"tool_calls"}]}
                                """;
            }
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", stream ? "text/event-stream" : "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (var output = exchange.getResponseBody()) {
                output.write(bytes);
            }
        });
        server.start();
        try {
            var model = OpenAiChatModel.builder()
                .options(OpenAiChatOptions.builder()
                    .baseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/v1")
                    .apiKey("test")
                    .model("default")
                    .streamUsage(defaultUsage)
                    .build())
                .build();
            var properties = new AgentProperties(2000, 32000, "", Duration.ofSeconds(10), Duration.ofSeconds(10),
                    Duration.ofSeconds(10));
            var executor = new AgentRequestExecutor(ignored -> List.of(tool), JSON, properties,
                    ObservationRegistry.NOOP);
            var client = new AgentClientFactory(executor, properties).create(AgentDefinition
                .builder("usage", ChatClient.builder(model).defaultAdvisors(new CopyingAdvisor()).build())
                .toolResolver(ignored -> List.of(tool))
                .build());
            var options = OpenAiChatOptions.builder().model("prepared").temperature(0.25).build();
            if (!usage.equals("unset")) {
                options = options.mutate().streamUsage(Boolean.parseBoolean(usage)).build();
            }
            var prepared = AgentPreparationResult.builder().options(options).build();
            var request = AgentRequest.builder("question").prepare((input, context) -> prepared).build();
            var responses = client.chatResponseStream(request);
            // 同一请求重复调用/订阅，不能把修复状态留在上一次执行中。
            for (int i = 0; i < 2; i++) {
                if (streaming) {
                    var text = responses.mapNotNull(r -> r.chatResponse().getResult().getOutput().getText())
                        .collectList()
                        .block(Duration.ofSeconds(10));
                    assertThat(String.join("", text)).isEqualTo("answer");
                }
                else {
                    assertThat(client.chatResponse(request).chatResponse().getResult().getOutput().getText())
                        .isEqualTo("answer");
                }
            }
            assertThat(calls.get()).isEqualTo(toolRoundtrip ? 2 : 0);
            assertThat(captured).hasSize(toolRoundtrip ? 4 : 2).allSatisfy(body -> {
                assertThat(body.path("model").asString()).isEqualTo("prepared");
                assertThat(body.path("temperature").asDouble()).isEqualTo(0.5);
                assertThat(body.path("stream").asBoolean()).isEqualTo(streaming);
                if (streaming && !usage.equals("unset")) {
                    assertThat(body.path("stream_options").path("include_usage").booleanValue())
                        .isEqualTo(Boolean.parseBoolean(usage));
                    assertThat(body.path("stream_options").has("include_usage")).isTrue();
                }
                else if (streaming) {
                    assertThat(body.path("stream_options").path("include_usage").booleanValue())
                        .isEqualTo(defaultUsage);
                }
                else {
                    assertThat(body.has("stream_options")).isFalse();
                }
            });
        }
        finally {
            server.stop(0);
        }
    }

    private static final class CopyingAdvisor implements CallAdvisor, StreamAdvisor {

        public ChatClientResponse adviseCall(ChatClientRequest request, CallAdvisorChain chain) {
            return chain.nextCall(copy(request));
        }

        public Flux<ChatClientResponse> adviseStream(ChatClientRequest request, StreamAdvisorChain chain) {
            return chain.nextStream(copy(request));
        }

        private ChatClientRequest copy(ChatClientRequest request) {
            var options = ((OpenAiChatOptions) request.prompt().getOptions()).mutate().temperature(0.5).build();
            return request.mutate().prompt(request.prompt().mutate().chatOptions(options).build()).build();
        }

        public String getName() {
            return "copy-options";
        }

        public int getOrder() {
            return Integer.MAX_VALUE - 2;
        }

    }

}
