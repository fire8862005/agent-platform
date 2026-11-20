package quick.start.boot.agentplatform.demo;

import com.sun.net.httpserver.HttpServer;
import io.micrometer.observation.ObservationRegistry;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import quick.start.boot.agentplatform.springai.AgentClientFactory;
import quick.start.boot.agentplatform.springai.AgentDefinition;
import quick.start.boot.agentplatform.springai.AgentPreparationResult;
import quick.start.boot.agentplatform.springai.AgentRequest;
import quick.start.boot.agentplatform.springai.AgentRequestExecutor;
import quick.start.boot.agentplatform.springai.AgentStreamEvent;
import quick.start.boot.agentplatform.springai.config.AgentProperties;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.assertThat;

class OpenAiImageIntegrationTest {

    @Test
    void sendsPreparedTextAndPngAndJpegDataUrlsForCallAndStream() throws IOException {
        var json = new ObjectMapper();
        var captured = new CopyOnWriteArrayList<JsonNode>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            try (exchange) {
                var body = json.readTree(exchange.getRequestBody());
                captured.add(body);
                boolean stream = body.path("stream").asBoolean();
                String response = stream
                        ? """
                                data: {"id":"test","object":"chat.completion.chunk","created":1,"model":"test","choices":[{"index":0,"delta":{"role":"assistant","content":"ok"},"finish_reason":"stop"}]}

                                data: [DONE]

                                """
                        : """
                                {"id":"test","object":"chat.completion","created":1,"model":"test","choices":[{"index":0,"message":{"role":"assistant","content":"ok"},"finish_reason":"stop"}]}
                                """;
                byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", stream ? "text/event-stream" : "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        try {
            var model = OpenAiChatModel.builder()
                .options(OpenAiChatOptions.builder()
                    .baseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/v1")
                    .apiKey("test")
                    .model("test-vision")
                    .build())
                .build();
            var timeout = Duration.ofSeconds(10);
            var properties = new AgentProperties(2000, 32000, "", timeout, timeout, timeout);
            var executor = new AgentRequestExecutor(ignored -> List.of(), json, properties, ObservationRegistry.NOOP);
            var client = new AgentClientFactory(executor, properties)
                .create(AgentDefinition.builder("vision", ChatClient.builder(model).build()).build());
            byte[] png = image("png");
            byte[] jpeg = image("jpeg");
            var request = AgentRequest.builder("original text")
                .prepare((input,
                        context) -> AgentPreparationResult.builder().user(new UserMessage("prepared text")).build())
                .build()
                .withImage(png)
                .withImage(jpeg);

            assertThat(client.answer(request).answer()).isEqualTo("ok");
            assertThat(client.answerStream(request).blockLast(timeout)).isInstanceOfSatisfying(
                    AgentStreamEvent.Complete.class,
                    complete -> assertThat(complete.result().answer()).isEqualTo("ok"));
            assertThat(captured).extracting(body -> body.path("stream").asBoolean()).containsExactly(false, true);
            assertThat(captured).allSatisfy(body -> {
                var user = body.path("messages")
                    .valueStream()
                    .filter(message -> "user".equals(message.path("role").asString()))
                    .toList();
                assertThat(user).singleElement().satisfies(message -> {
                    var parts = message.path("content").valueStream().toList();
                    assertThat(parts).extracting(part -> part.path("type").asString())
                        .containsExactly("text", "image_url", "image_url");
                    assertThat(parts.get(0).path("text").asString()).isEqualTo("prepared text");
                    assertImage(parts.get(1), "image/png", png);
                    assertImage(parts.get(2), "image/jpeg", jpeg);
                });
            });
        }
        finally {
            server.stop(0);
        }
    }

    private static void assertImage(JsonNode part, String mime, byte[] bytes) {
        assertThat(part.path("image_url").path("url").asString())
            .isEqualTo("data:" + mime + ";base64," + Base64.getEncoder().encodeToString(bytes));
    }

    private static byte[] image(String format) throws IOException {
        var output = new ByteArrayOutputStream();
        assertThat(ImageIO.write(new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB), format, output)).isTrue();
        return output.toByteArray();
    }

}
