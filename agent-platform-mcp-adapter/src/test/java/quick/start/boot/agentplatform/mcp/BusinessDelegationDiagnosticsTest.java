package quick.start.boot.agentplatform.mcp;

import java.time.Instant;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

@ExtendWith(OutputCaptureExtension.class)
class BusinessDelegationDiagnosticsTest {

    @Test
    void distinctFailuresKeepSafeCategoriesTimingsAndIndependentReferences(CapturedOutput output) {
        var references = new java.util.HashSet<String>();
        for (String scenario : Set.of("302", "403", "503", "timeout", "identity", "expired", "header", "malformed",
                "empty", "array")) {
            var builder = RestClient.builder().baseUrl("https://private-broker.example/resolve");
            var server = MockRestServiceServer.bindTo(builder).build();
            var expected = server.expect(requestTo("https://private-broker.example/resolve"));
            switch (scenario) {
                case "302" -> expected.andRespond(withStatus(HttpStatus.FOUND).body("private-error-body"));
                case "empty" -> expected.andRespond(withSuccess("", MediaType.APPLICATION_JSON));
                case "array" -> expected.andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
                case "403" -> expected.andRespond(withStatus(HttpStatus.FORBIDDEN).body("private-error-body"));
                case "503" ->
                    expected.andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE).body("private-error-body"));
                case "timeout" -> expected.andRespond(request -> {
                    throw new java.net.SocketTimeoutException("private-host");
                });
                case "malformed" ->
                    expected.andRespond(withSuccess("private-invalid-json", MediaType.APPLICATION_JSON));
                default -> expected.andRespond(withSuccess(response(scenario), MediaType.APPLICATION_JSON));
            }
            var resolver = new HttpBusinessCredentialResolver(builder.build(), "orders", Set.of("Authorization"));
            long started = System.nanoTime();
            var failure = catchThrowableOfType(() -> resolver.resolve(caller()), IllegalStateException.class);
            long elapsed = System.nanoTime() - started;
            assertThat(failure).hasMessageStartingWith("Business delegation unavailable or invalid").hasNoCause();
            assertThat(stack(failure)).doesNotContain("private-", "business-secret");
            var end = output.getAll()
                .lines()
                .filter(line -> line.contains("agent.mcp.delegation.end"))
                .toList()
                .getLast();
            assertThat(end).contains("outcome=failed", "durationMs=", "durationNs=");
            String category = switch (scenario) {
                case "302", "403", "503" -> "HTTP";
                case "timeout" -> "TIMEOUT";
                case "identity" -> "IDENTITY";
                case "expired" -> "EXPIRED";
                case "header" -> "INVALID_CREDENTIALS";
                default -> "INVALID_RESPONSE";
            };
            assertThat(end).contains("category=" + category);
            if (Set.of("302", "403", "503").contains(scenario)) {
                assertThat(end).contains("httpStatus=" + scenario);
            }
            assertTiming(end);
            assertThat(durationNs(end)).isLessThanOrEqualTo(elapsed);
            var matcher = java.util.regex.Pattern.compile("delegationId=([a-f0-9-]{36})").matcher(end);
            assertThat(matcher.find()).isTrue();
            String reference = matcher.group(1);
            assertThat(references.add(reference)).isTrue();
            assertThat(failure.getMessage()).contains(reference);
            assertThat(output.getAll()).contains("agent.mcp.delegation.start delegationId=" + reference)
                .doesNotContain("private-", "business-secret", "alice");
            server.verify();
        }
    }

    @Test
    void successLogsTimingWithoutCredentialsOrIdentity(CapturedOutput output) {
        var builder = RestClient.builder().baseUrl("https://private-broker.example/resolve");
        var server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://private-broker.example/resolve"))
            .andRespond(withSuccess(response("success"), MediaType.APPLICATION_JSON));
        var result = new HttpBusinessCredentialResolver(builder.build(), "orders", Set.of("Authorization"))
            .resolve(caller());
        assertThat(result.headers()).containsEntry("Authorization", "Bearer business-secret");
        assertThat(output.getAll())
            .contains("agent.mcp.delegation.start", "agent.mcp.delegation.end", "outcome=succeeded", "durationMs=")
            .doesNotContain("private-", "business-secret", "alice");
        assertTiming(output.getAll()
            .lines()
            .filter(line -> line.contains("agent.mcp.delegation.end"))
            .findFirst()
            .orElseThrow());
        server.verify();
    }

    @Test
    void nestedNetworkAndControlFailuresKeepSafeTypes(CapturedOutput output) {
        var cases = java.util.Map.ofEntries(
                java.util.Map.entry(new java.net.ConnectException("private-host"), "NETWORK"),
                java.util.Map.entry(new java.net.UnknownHostException("private-host"), "NETWORK"),
                java.util.Map.entry(new java.net.NoRouteToHostException("private-host"), "NETWORK"),
                java.util.Map.entry(new java.net.http.HttpTimeoutException("private-host"), "TIMEOUT"),
                java.util.Map.entry(new java.util.concurrent.TimeoutException("private-host"), "TIMEOUT"),
                java.util.Map.entry(new javax.net.ssl.SSLException("private-cert"), "TLS"),
                java.util.Map.entry(new InterruptedException("private-interrupt"), "CANCELLED"),
                java.util.Map.entry(new java.util.concurrent.CancellationException("private-cancel"), "CANCELLED"),
                java.util.Map.entry(new org.springframework.web.client.HttpServerErrorException(HttpStatus.BAD_GATEWAY,
                        "private-status", org.springframework.http.HttpHeaders.EMPTY,
                        "private-response".getBytes(java.nio.charset.StandardCharsets.UTF_8),
                        java.nio.charset.StandardCharsets.UTF_8), "HTTP"));
        cases.forEach((source, category) -> {
            var builder = RestClient.builder().baseUrl("https://private-broker.example/resolve");
            var server = MockRestServiceServer.bindTo(builder).build();
            server.expect(requestTo("https://private-broker.example/resolve")).andRespond(request -> {
                throw new java.util.concurrent.CompletionException(source);
            });
            var failure = catchThrowableOfType(
                    () -> new HttpBusinessCredentialResolver(builder.build(), "orders", Set.of("Authorization"))
                        .resolve(caller()),
                    IllegalStateException.class);
            var end = output.getAll()
                .lines()
                .filter(line -> line.contains("agent.mcp.delegation.end"))
                .toList()
                .getLast();
            assertThat(end).contains("category=" + category, "stage=REQUEST",
                    "errorType=java.util.concurrent.CompletionException",
                    "rootCauseType=" + source.getClass().getName());
            assertThat(end).contains(
                    "httpStatus=" + (source instanceof org.springframework.web.client.RestClientResponseException http
                            ? http.getStatusCode().value() : null));
            assertThat(failure).hasNoCause();
            assertThat(output.getAll()).doesNotContain("private-");
            server.verify();
        });
    }

    @Test
    void unverifiedOrIncompleteIdentityNeverCallsBroker(CapturedOutput output) {
        var missingIssuer = new JwtAuthenticationToken(
                Jwt.withTokenValue("private-token").header("alg", "RS256").subject("alice").build(),
                java.util.List.of());
        var missingSubject = new JwtAuthenticationToken(
                Jwt.withTokenValue("private-token").header("alg", "RS256").issuer("https://private-id.example").build(),
                java.util.List.of());
        var unverified = new JwtAuthenticationToken(caller().getToken());
        var broker = org.mockito.Mockito.mock(RestClient.class);
        var resolver = new HttpBusinessCredentialResolver(broker, "orders", Set.of("Authorization"));
        for (var identity : java.util.Arrays.asList(null, missingIssuer, missingSubject, unverified)) {
            assertThatThrownBy(() -> resolver.resolve(identity)).isInstanceOf(IllegalStateException.class).hasNoCause();
        }
        org.mockito.Mockito.verifyNoInteractions(broker);
        assertThat(output.getAll().lines().filter(line -> line.contains("agent.mcp.delegation.end"))).hasSize(4)
            .allSatisfy(line -> assertThat(line).contains("stage=IDENTITY", "category=IDENTITY"));
        assertThat(output.getAll()).doesNotContain("private-", "alice");
    }

    @Test
    void exceptionMessagesAndCauseCyclesCannotInventHttpStatus(CapturedOutput output) {
        var first = new IllegalStateException() {
            @Override
            public String getMessage() {
                throw new AssertionError("Do not read original message");
            }

            @Override
            public String toString() {
                throw new AssertionError("Do not render original exception");
            }
        };
        var second = new IllegalArgumentException("HTTP 403 private-token");
        first.initCause(second);
        second.initCause(first);
        var builder = RestClient.builder().baseUrl("https://private-broker.example/resolve");
        var server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("https://private-broker.example/resolve")).andRespond(request -> {
            throw first;
        });
        org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(java.time.Duration.ofSeconds(3), () -> {
            assertThatThrownBy(
                    () -> new HttpBusinessCredentialResolver(builder.build(), "orders", Set.of("Authorization"))
                        .resolve(caller()))
                .isInstanceOf(IllegalStateException.class)
                .hasNoCause();
        });
        assertThat(output.getAll()).contains("category=INVALID_RESPONSE", "httpStatus=null").doesNotContain("private-");
        server.verify();
    }

    @Test
    void deepCauseChainsStopAtTheDocumentedLimit(CapturedOutput output) {
        Throwable chain = new javax.net.ssl.SSLException("private-cert");
        for (int i = 0; i < 16; i++) {
            chain = new IllegalStateException("private-wrapper", chain);
        }
        var broker = org.mockito.Mockito.mock(RestClient.class);
        org.mockito.Mockito.when(broker.post()).thenThrow((RuntimeException) chain);
        assertThatThrownBy(
                () -> new HttpBusinessCredentialResolver(broker, "orders", Set.of("Authorization")).resolve(caller()))
            .isInstanceOf(IllegalStateException.class)
            .hasNoCause();
        assertThat(output.getAll())
            .contains("category=INVALID_RESPONSE", "rootCauseType=java.lang.IllegalStateException", "httpStatus=null")
            .doesNotContain("private-", "SSLException");
    }

    private static void assertTiming(String line) {
        var matcher = java.util.regex.Pattern.compile("durationMs=(\\d+) durationNs=(\\d+)").matcher(line);
        assertThat(matcher.find()).isTrue();
        long nanos = Long.parseLong(matcher.group(2));
        assertThat(nanos).isPositive();
        assertThat(Long.parseLong(matcher.group(1))).isEqualTo(nanos / 1_000_000);
    }

    private static long durationNs(String line) {
        var matcher = java.util.regex.Pattern.compile("durationNs=(\\d+)").matcher(line);
        assertThat(matcher.find()).isTrue();
        return Long.parseLong(matcher.group(1));
    }

    private static JwtAuthenticationToken caller() {
        return new JwtAuthenticationToken(Jwt.withTokenValue("private-mcp-token")
            .header("alg", "RS256")
            .issuer("https://private-id.example")
            .subject("alice")
            .expiresAt(Instant.now().plusSeconds(60))
            .build(), java.util.List.of());
    }

    private static String response(String scenario) {
        return "{\"issuer\":\"https://private-id.example\",\"subject\":\""
                + (scenario.equals("identity") ? "bob" : "alice") + "\",\"resource\":\"orders\",\"headers\":{\""
                + (scenario.equals("header") ? "Host" : "Authorization")
                + "\":\"Bearer business-secret\"},\"expiresAt\":\""
                + Instant.now().plusSeconds(scenario.equals("expired") ? -60 : 60) + "\"}";
    }

    private static String stack(Throwable error) {
        var writer = new java.io.StringWriter();
        error.printStackTrace(new java.io.PrintWriter(writer));
        return writer.toString();
    }

}
