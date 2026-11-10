package quick.start.boot.agentplatform.mcp.client;

import java.net.ConnectException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletionException;
import javax.net.ssl.SSLException;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpTransportException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.http.HttpStatus;
import quick.start.boot.agentplatform.springai.AgentExecutionException;
import static org.assertj.core.api.Assertions.*;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

@ExtendWith(OutputCaptureExtension.class)
class McpDiagnosticTest {

    @Test
    void credentialHttpFailureKeepsSafeStatusAndCorrelatesWithExecution(CapturedOutput output) throws Exception {
        var headers = new HttpHeaders();
        headers.setBearerAuth("private-token");
        var source = HttpClientErrorException.create(HttpStatus.FORBIDDEN, "private-status", headers,
                "private-body".getBytes(java.nio.charset.StandardCharsets.UTF_8),
                java.nio.charset.StandardCharsets.UTF_8);
        var error = execute(source);
        assertThat(error.getCause()).isInstanceOfSatisfying(McpConnectionException.class, failure -> {
            assertThat(failure.category()).isEqualTo(McpConnectionException.Category.HTTP);
            assertThat(failure.httpStatus()).isEqualTo(403);
            assertThat(failure.rootCauseType()).isEqualTo(source.getClass().getName());
            assertThat(failure.getCause()).isNull();
        });
        assertThat(output.getAll().lines().filter(line -> line.contains("agent.mcp.connection.failed"))).singleElement()
            .satisfies(line -> assertThat(line).contains("executionId=" + error.executionId(), "connection=business",
                    "stage=CREDENTIAL", "category=HTTP", "httpStatus=403"));
        assertThat(output.getAll()).doesNotContain("private-");
        assertThat(stack(error)).doesNotContain("private-");
    }

    @Test
    void failureLogIsSearchableByExecutionAndConnectionWithoutExposingCredentialMessages(CapturedOutput output)
            throws Exception {
        var error = execute(new CompletionException(new ConnectException("private-host-and-token")));
        assertThat(output.getAll().lines().filter(line -> line.contains("agent.mcp.connection.failed"))).singleElement()
            .satisfies(line -> assertThat(line).contains("executionId=" + error.executionId(), "connection=business",
                    "stage=CREDENTIAL", "category=NETWORK", "rootCauseType=java.net.ConnectException"));
        assertThat(output.getAll()).doesNotContain("private-host-and-token");
    }

    @Test
    void supportedNetworkAndControlTypesKeepTheirCategories() throws Exception {
        for (var source : Map
            .of(new java.net.SocketTimeoutException("private-timeout"), McpConnectionException.Category.TIMEOUT,
                    new java.util.concurrent.TimeoutException("private-deadline"),
                    McpConnectionException.Category.TIMEOUT, new java.net.UnknownHostException("private-dns"),
                    McpConnectionException.Category.NETWORK, new java.net.NoRouteToHostException("private-route"),
                    McpConnectionException.Category.NETWORK, new InterruptedException("private-interruption"),
                    McpConnectionException.Category.CANCELLED)
            .entrySet()) {
            var failure = (McpConnectionException) execute(new CompletionException(source.getKey())).getCause();
            assertThat(failure.category()).isEqualTo(source.getValue());
        }
    }

    @Test
    void typedNestedFailuresAreClassifiedWithoutReadingMessages() throws Exception {
        for (var source : Map
            .of(new HttpTimeoutException("private-timeout"), McpConnectionException.Category.TIMEOUT,
                    new ConnectException("private-host"), McpConnectionException.Category.NETWORK,
                    new SSLException("private-certificate"), McpConnectionException.Category.TLS,
                    new java.util.concurrent.CancellationException("private-cancel"),
                    McpConnectionException.Category.CANCELLED,
                    new McpError(new McpSchema.JSONRPCResponse.JSONRPCError(-32603, "private-rpc", "private-data")),
                    McpConnectionException.Category.PROTOCOL)
            .entrySet()) {
            var wrapped = new CompletionException(source.getKey());
            var error = execute(wrapped);
            assertThat(error.getCause()).isInstanceOfSatisfying(McpConnectionException.class, failure -> {
                assertThat(failure.category()).isEqualTo(source.getValue());
                assertThat(failure.rootCauseType()).isEqualTo(source.getKey().getClass().getName());
                assertThat(failure.errorType()).isEqualTo(CompletionException.class.getName());
                assertThat(failure.httpStatus()).isNull();
            });
            assertThat(stack(error)).doesNotContain("private-");
        }
    }

    @Test
    void actualSdkDenialDoesNotInventAnHttpStatus(CapturedOutput output) throws Exception {
        try (var server = new McpAgentToolsTest.ProtocolServer()) {
            server.rejectMethod = "initialize";
            var tools = McpAgentToolsTest.tools(server);
            var error = catchThrowableOfType(
                    () -> McpAgentToolsTest.agent(tools).answer(McpAgentToolsTest.request(tools, "alice", "tenant-a")),
                    AgentExecutionException.class);
            assertThat(error.getCause()).isInstanceOfSatisfying(McpConnectionException.class, failure -> {
                assertThat(failure.stage()).isEqualTo(McpConnectionException.Stage.INITIALIZE);
                assertThat(failure.httpStatus()).isNull();
            });
            assertThat(output.getAll()).contains("agent.mcp.connection.failed executionId=" + error.executionId());
        }
    }

    @Test
    void arbitraryMessagesCyclesAndDeepChainsCannotSupplyDiagnosticFields() throws Exception {
        var first = new IllegalStateException("HTTP 401 Bearer private-token") {
            @Override
            public String getMessage() {
                throw new AssertionError("Must not inspect message");
            }

            @Override
            public String toString() {
                throw new AssertionError("Must not render original error");
            }
        };
        var second = new IllegalArgumentException("private-response");
        first.initCause(second);
        second.initCause(first);
        assertTimeoutPreemptively(Duration.ofSeconds(3), () -> {
            var error = execute(first);
            var failure = (McpConnectionException) error.getCause();
            assertThat(failure.category()).isEqualTo(McpConnectionException.Category.CREDENTIAL);
            assertThat(failure.httpStatus()).isNull();
        });
        Throwable deep = new ConnectException("private-host");
        for (int i = 0; i < 30; i++) {
            deep = new IllegalStateException("private-wrapper", deep);
        }
        var failure = (McpConnectionException) execute(new CompletionException(deep)).getCause();
        assertThat(failure.category()).isEqualTo(McpConnectionException.Category.CREDENTIAL);
        var transport = (McpConnectionException) execute(new McpTransportException("HTTP 401 private-body")).getCause();
        assertThat(transport.category()).isEqualTo(McpConnectionException.Category.TRANSPORT);
        assertThat(transport.httpStatus()).isNull();
    }

    private static AgentExecutionException execute(RuntimeException source) throws Exception {
        try (var server = new McpAgentToolsTest.ProtocolServer()) {
            var tools = new McpAgentTools(new McpClientProperties(Map.of("business", server.connection())),
                    (name, caller) -> {
                        throw source;
                    });
            return catchThrowableOfType(
                    () -> McpAgentToolsTest.agent(tools).answer(McpAgentToolsTest.request(tools, "alice", "tenant-a")),
                    AgentExecutionException.class);
        }
    }

    private static String stack(Throwable error) {
        var text = new java.io.StringWriter();
        error.printStackTrace(new java.io.PrintWriter(text));
        return text.toString();
    }

}
