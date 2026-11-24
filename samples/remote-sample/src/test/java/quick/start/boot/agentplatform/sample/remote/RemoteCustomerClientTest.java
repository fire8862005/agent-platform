package quick.start.boot.agentplatform.sample.remote;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.web.client.RestClient;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RemoteCustomerClientTest {

    private final RemoteToolConfiguration configuration = new RemoteToolConfiguration();

    @Test
    void queriesControlledPathAndValidatesResponseCustomerId() throws Exception {
        var requestPath = new AtomicReference<String>();
        var hits = new AtomicInteger();
        var server = startServer((path) -> {
            hits.incrementAndGet();
            requestPath.set(path);
            return switch (path) {
                case "/customers/C1001" ->
                    new StubResponse(200, "{\"customerId\":\"C1001\",\"status\":\"ACTIVE\",\"name\":\"张三\"}");
                case "/customers/MISMATCH" -> new StubResponse(200, "{\"customerId\":\"OTHER\",\"status\":\"ACTIVE\"}");
                default -> new StubResponse(404, "{\"detail\":\"internal-secret-body\"}");
            };
        });
        try {
            var baseUrl = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
            var properties = new RemoteToolProperties(baseUrl, Duration.ofSeconds(2), Duration.ofSeconds(2));
            var client = configuration.remoteCustomerClient(RestClient.builder(), properties);

            assertThat(client.query("C1001")).containsEntry("customerId", "C1001").containsEntry("status", "ACTIVE");
            assertThat(requestPath.get()).isEqualTo("/customers/C1001");

            assertThatThrownBy(() -> client.query("MISMATCH")).isInstanceOf(IllegalStateException.class)
                .hasMessage("远程客户响应无效");

            assertThatThrownBy(() -> client.query("MISSING")).isInstanceOf(IllegalStateException.class)
                .hasMessage("远程客户系统返回 HTTP 404")
                .hasMessageNotContaining("internal-secret-body");

            int hitsBeforeBlank = hits.get();
            assertThatThrownBy(() -> client.query("   ")).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("customerId");
            assertThatThrownBy(() -> client.query(null)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("customerId");
            assertThat(hits).hasValue(hitsBeforeBlank);

            ToolCallback[] callbacks = configuration.remoteCustomerTools(client).getToolCallbacks();
            assertThat(callbacks).hasSize(1);
            assertThat(callbacks[0].getToolDefinition().name()).isEqualTo(RemoteToolCatalog.CUSTOMER_QUERY);
        }
        finally {
            server.stop(0);
        }
    }

    @Test
    void validatesRemoteToolPropertiesBoundaries() {
        var validUri = URI.create("https://api.example.com");
        assertThat(new RemoteToolProperties(validUri, Duration.ofSeconds(1), Duration.ofSeconds(2)).remoteBaseUrl())
            .isEqualTo(validUri);

        assertThatThrownBy(() -> new RemoteToolProperties(URI.create("ftp://example.com"), Duration.ofSeconds(1),
                Duration.ofSeconds(1)))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RemoteToolProperties(URI.create("http:///no-host"), Duration.ofSeconds(1),
                Duration.ofSeconds(1)))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RemoteToolProperties(validUri, Duration.ZERO, Duration.ofSeconds(1)))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RemoteToolProperties(validUri, Duration.ofSeconds(1), Duration.ofSeconds(-1)))
            .isInstanceOf(IllegalArgumentException.class);
    }

    private HttpServer startServer(java.util.function.Function<String, StubResponse> handler) throws IOException {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            var response = handler.apply(exchange.getRequestURI().getRawPath());
            byte[] bytes = response.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(response.status(), bytes.length);
            try (var out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
        return server;
    }

    private record StubResponse(int status, String body) {
    }

}
