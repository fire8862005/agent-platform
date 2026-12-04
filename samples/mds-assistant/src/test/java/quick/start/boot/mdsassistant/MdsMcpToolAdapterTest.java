package quick.start.boot.mdsassistant;

import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import quick.start.boot.agentplatform.core.BusinessQueryCatalog;
import quick.start.boot.agentplatform.mcp.BusinessCredentials;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class MdsMcpToolAdapterTest {

    private final JsonMapper json = JsonMapper.builder().build();

    private final RestClient.Builder http = RestClient.builder().baseUrl("http://mds.test");

    private final MockRestServiceServer server = MockRestServiceServer.bindTo(http).build();

    @Test
    void adapterHoldsNoRawCatalogOrHandlerAndExportsStrictSchemasOnlyForStage0Subset() {
        for (var field : MdsMcpToolAdapter.class.getDeclaredFields()) {
            assertThat(field.getType())
                .as("MdsMcpToolAdapter field %s must not retain raw catalog or capability", field.getName())
                .isNotEqualTo(BusinessQueryCatalog.class)
                .isNotEqualTo(BusinessQueryCatalog.Capability.class)
                .isNotEqualTo(MdsCapabilityCatalog.Assembly.class);
        }

        var assembly = MdsCapabilityCatalog.assemble(new MdsQueries(http.build()));
        var adapter = new MdsMcpToolAdapter(assembly.exposedExecutor(MdsCapabilityCatalog.STAGE_0_MCP_CAPABILITY_IDS),
                json);

        assertThat(adapter.exposedDescriptions()).extracting(BusinessQueryCatalog.CapabilityDescription::id)
            .containsExactlyInAnyOrder(MdsCapabilityCatalog.EQUIPMENT_MASTER, MdsCapabilityCatalog.FLOW_STEP_OVERVIEW);
        assertThat(adapter.toolCallbacks()).hasSize(2);

        var eqpSchema = json.readTree(adapter.inputSchema(MdsCapabilityCatalog.EQUIPMENT_MASTER));
        assertThat(eqpSchema.path("type").asString()).isEqualTo("object");
        assertThat(eqpSchema.path("additionalProperties").asBoolean()).isFalse();
        assertThat(eqpSchema.path("required").toString()).contains("ident");
        assertThat(eqpSchema.path("properties").path("ident").path("pattern").asString()).isNotBlank();
        assertThat(eqpSchema.path("properties").path("ident").path("maxLength").asInt()).isEqualTo(128);
        assertThat(adapter.inputSchema(MdsCapabilityCatalog.FLOW_DETAIL)).isNull();
    }

    @Test
    void enforcesToolIdScopeBeforeArgumentSchemaAndDefersMdsCredentialResolution() {
        var assembly = MdsCapabilityCatalog.assemble(new MdsQueries(http.build()));
        var adapter = new MdsMcpToolAdapter(assembly.exposedExecutor(MdsCapabilityCatalog.STAGE_0_MCP_CAPABILITY_IDS),
                json);
        var credCalls = new AtomicInteger();
        Supplier<BusinessCredentials> creds = () -> {
            credCalls.incrementAndGet();
            return mdsCredentials("alice-mds-token");
        };

        // V8-1 zero-oracle: registered-but-unexposed tool with broken JSON / missing
        // params fails at scope gate.
        for (var rawInput : List.of("{bad-json", "{}", "{\"url\":\"http://evil\"}")) {
            assertThatThrownBy(() -> adapter.callTool(MdsCapabilityCatalog.FLOW_DETAIL, rawInput, creds))
                .isInstanceOf(MdsMcpToolAdapter.ToolExecutionException.class)
                .extracting(error -> ((MdsMcpToolAdapter.ToolExecutionException) error).code())
                .isEqualTo("UNSUPPORTED_TOOL");
        }
        assertThatThrownBy(() -> adapter.callTool("assistant.capabilities", "{}", creds))
            .isInstanceOf(MdsMcpToolAdapter.ToolExecutionException.class)
            .extracting(error -> ((MdsMcpToolAdapter.ToolExecutionException) error).code())
            .isEqualTo("UNSUPPORTED_TOOL");

        // Exposed tool rejects unexpected/forged parameters, non-string JSON types,
        // missing required, and invalid pattern before credentials.
        for (var badArgs : List.of("{}", "{\"ident\":\"\"}", "{\"ident\":123}", "{\"ident\":true}",
                "{\"ident\":[\"EQP01\"]}", "{\"ident\":{\"id\":\"EQP01\"}}", "{\"ident\":\"../evil\"}",
                "{\"ident\":\"EQP01\",\"MPERM_OP_ID\":\"Admin_All\"}",
                "{\"ident\":\"EQP01\",\"url\":\"/api/EQ01/SvcDeleteObject\"}")) {
            assertThatThrownBy(() -> adapter.callTool(MdsCapabilityCatalog.EQUIPMENT_MASTER, badArgs, creds))
                .isInstanceOf(MdsMcpToolAdapter.ToolExecutionException.class)
                .extracting(error -> ((MdsMcpToolAdapter.ToolExecutionException) error).code())
                .isEqualTo("INVALID_ARGUMENTS");
        }
        assertThat(credCalls).hasValue(0);
        server.verify();
    }

    @Test
    void emptyExposedSetIsSafeAllDisabledWhileDeploymentPolicyCanRequireNonEmptyExposure() {
        var assembly = MdsCapabilityCatalog.assemble(new MdsQueries(http.build()));
        var disabled = new MdsMcpToolAdapter(assembly.exposedExecutor(Set.of()), json);
        var credCalls = new AtomicInteger();

        assertThat(disabled.toolCallbacks()).isEmpty();
        assertThatThrownBy(() -> disabled.callTool(MdsCapabilityCatalog.EQUIPMENT_MASTER, "{bad", () -> {
            credCalls.incrementAndGet();
            return mdsCredentials("alice");
        })).isInstanceOf(MdsMcpToolAdapter.ToolExecutionException.class)
            .extracting(error -> ((MdsMcpToolAdapter.ToolExecutionException) error).code())
            .isEqualTo("UNSUPPORTED_TOOL");
        assertThat(credCalls).hasValue(0);

        var config = new MdsMcpConfiguration();
        assertThatThrownBy(
                () -> config.mdsMcpExposedExecutor(assembly, new MdsMcpConfiguration.Properties(true, Set.of(), true)))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("at least one exposed capability");
        assertThat(config.mdsMcpExposedExecutor(assembly, new MdsMcpConfiguration.Properties(true, Set.of(), false))
            .descriptions()).isEmpty();
    }

    @Test
    void executesStage0AtomicAndCompositeCapabilitiesWithLazyCredentialsAndFailClosedSemantics() {
        var assembly = MdsCapabilityCatalog.assemble(new MdsQueries(http.build()));
        var adapter = new MdsMcpToolAdapter(assembly.exposedExecutor(MdsCapabilityCatalog.STAGE_0_MCP_CAPABILITY_IDS),
                json);
        var credCalls = new AtomicInteger();
        Supplier<BusinessCredentials> creds = () -> {
            credCalls.incrementAndGet();
            return mdsCredentials("mds-user-secret-token");
        };

        // 1. Atomic equipment.master happy path
        server.expect(requestTo("http://mds.test/api/EQ01/SvcGetObjectInfo"))
            .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer mds-user-secret-token"))
            .andExpect(header("MPERM_OP_ID", "Equipment_Search"))
            .andExpect(content().json("{\"ident\":\"EQP01\",\"productionDataFlag\":false}"))
            .andRespond(withSuccess("""
                    {"code":0,"body":{"ident":"EQP01","fabIdent":"FAB_A","eqpKind":"Normal","curSetupState":"Deployed"}}
                    """, MediaType.APPLICATION_JSON));

        var eqp = adapter.callTool(MdsCapabilityCatalog.EQUIPMENT_MASTER, "{\"ident\":\"EQP01\"}", creds);
        assertThat(eqp.capability()).isEqualTo(MdsCapabilityCatalog.EQUIPMENT_MASTER);
        assertThat(eqp.total()).isEqualTo(1);
        assertThat(json.writeValueAsString(eqp)).contains("EQP01", "FAB_A")
            .doesNotContain("mds-user-secret-token", "Equipment_Search");
        assertThat(credCalls).hasValue(1);
        server.verify();

        // 2. Atomic equipment.master 403 -> fail-closed ACCESS_DENIED
        server.reset();
        server.expect(requestTo("http://mds.test/api/EQ01/SvcGetObjectInfo"))
            .andRespond(withStatus(HttpStatus.FORBIDDEN));
        assertThatThrownBy(
                () -> adapter.callTool(MdsCapabilityCatalog.EQUIPMENT_MASTER, "{\"ident\":\"EQP02\"}", creds))
            .isInstanceOf(MdsMcpToolAdapter.ToolExecutionException.class)
            .extracting(error -> ((MdsMcpToolAdapter.ToolExecutionException) error).code())
            .isEqualTo("ACCESS_DENIED");
        server.verify();

        // 3. Composite flow.step.overview parent missing -> short-circuits step 2
        server.reset();
        server.expect(requestTo("http://mds.test/utility/flow/searchFlowDetail"))
            .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer mds-user-secret-token"))
            .andRespond(withSuccess("{\"code\":0,\"body\":{}}", MediaType.APPLICATION_JSON));
        var missingFlow = adapter.callTool(MdsCapabilityCatalog.FLOW_STEP_OVERVIEW, "{\"ident\":\"NO_FLOW.1\"}", creds);
        assertThat(missingFlow.total()).isZero();
        assertThat(missingFlow.rows()).isEmpty();
        server.verify();

        // 4. Composite flow.step.overview step 2 returns 403 -> whole plan fails closed
        server.reset();
        server.expect(requestTo("http://mds.test/utility/flow/searchFlowDetail"))
            .andRespond(withSuccess(
                    """
                            {"code":0,"body":{"ident":"FLOW_A.1","processId":"FLOW_A","version":"1","description":"Main","procType":"Main","operationList":[{"opeNo":"10","stepIdent":"STEP_1.1"}]}}
                            """,
                    MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://mds.test/utility/flow/step/searchStepList"))
            .andRespond(withSuccess("{\"code\":403,\"message\":\"Forbidden\"}", MediaType.APPLICATION_JSON));
        assertThatThrownBy(
                () -> adapter.callTool(MdsCapabilityCatalog.FLOW_STEP_OVERVIEW, "{\"ident\":\"FLOW_A.1\"}", creds))
            .isInstanceOf(MdsMcpToolAdapter.ToolExecutionException.class)
            .extracting(error -> ((MdsMcpToolAdapter.ToolExecutionException) error).code())
            .isEqualTo("ACCESS_DENIED");
        server.verify();

        // 5. Non-Bearer / missing MDS credential fails closed without admin fallback
        assertThatThrownBy(() -> adapter.callTool(MdsCapabilityCatalog.EQUIPMENT_MASTER, "{\"ident\":\"EQP01\"}",
                () -> new BusinessCredentials(Map.of("X-Other", "value"), Instant.now().plusSeconds(60),
                        Set.of("X-Other"))))
            .isInstanceOf(MdsMcpToolAdapter.ToolExecutionException.class)
            .extracting(error -> ((MdsMcpToolAdapter.ToolExecutionException) error).code())
            .isEqualTo("MISSING_MDS_CREDENTIAL");
    }

    @Test
    void compositeToolMapsRealDownstreamDeadlineTimeoutToDeadlineExceeded() throws Exception {
        var httpServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            httpServer.createContext(MdsQueries.DETAIL_SOURCE, exchange -> {
                byte[] body = """
                        {"code":0,"body":{"ident":"FLOW_T.1","processId":"FLOW_T","version":"1","description":"Timeout","procType":"Main","operationList":[{"opeNo":"10","stepIdent":"STEP_T.1"}]}}
                        """
                    .getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            httpServer.createContext(MdsQueries.STEP_SOURCE, exchange -> {
                try {
                    Thread.sleep(500);
                }
                catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
                byte[] body = "{\"code\":0,\"body\":[]}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            httpServer.start();

            var httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
            var factory = new MdsDeadlineHttpRequestFactory(httpClient, Duration.ofSeconds(5));
            var client = RestClient.builder()
                .requestFactory(factory)
                .baseUrl("http://127.0.0.1:" + httpServer.getAddress().getPort())
                .build();
            var assembly = MdsCapabilityCatalog.assemble(new MdsQueries(client, false, Duration.ofMillis(200)));
            var adapter = new MdsMcpToolAdapter(
                    assembly.exposedExecutor(MdsCapabilityCatalog.STAGE_0_MCP_CAPABILITY_IDS), json);

            assertThatThrownBy(() -> adapter.callTool(MdsCapabilityCatalog.FLOW_STEP_OVERVIEW,
                    "{\"ident\":\"FLOW_T.1\"}", () -> mdsCredentials("mds-alice")))
                .isInstanceOf(MdsMcpToolAdapter.ToolExecutionException.class)
                .extracting(error -> ((MdsMcpToolAdapter.ToolExecutionException) error).code())
                .isEqualTo("DEADLINE_EXCEEDED");

            // Reverse direction: composite deadline (5s) > per-request read timeout
            // (150ms) -> independent request
            // timeout fails closed as sanitized INTERNAL_ERROR, NOT DEADLINE_EXCEEDED.
            var shortRequestFactory = new MdsDeadlineHttpRequestFactory(httpClient, Duration.ofMillis(150));
            var shortRequestClient = RestClient.builder()
                .requestFactory(shortRequestFactory)
                .baseUrl("http://127.0.0.1:" + httpServer.getAddress().getPort())
                .build();
            var longDeadlineAssembly = MdsCapabilityCatalog
                .assemble(new MdsQueries(shortRequestClient, false, Duration.ofSeconds(5)));
            var longDeadlineAdapter = new MdsMcpToolAdapter(
                    longDeadlineAssembly.exposedExecutor(MdsCapabilityCatalog.STAGE_0_MCP_CAPABILITY_IDS), json);
            assertThatThrownBy(() -> longDeadlineAdapter.callTool(MdsCapabilityCatalog.FLOW_STEP_OVERVIEW,
                    "{\"ident\":\"FLOW_T.1\"}", () -> mdsCredentials("mds-alice")))
                .isInstanceOf(MdsMcpToolAdapter.ToolExecutionException.class)
                .extracting(error -> ((MdsMcpToolAdapter.ToolExecutionException) error).code())
                .isEqualTo("INTERNAL_ERROR");
        }
        finally {
            httpServer.stop(0);
        }
    }

    @Test
    void compositeToolDoesNotMisclassifyConnectTimeoutBeforeDeadlineAsDeadlineExceeded() throws Exception {
        var httpServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            httpServer.createContext(MdsQueries.DETAIL_SOURCE, exchange -> {
                byte[] body = """
                        {"code":0,"body":{"ident":"FLOW_CT.1","processId":"FLOW_CT","version":"1","description":"Connect Timeout","procType":"Main","operationList":[{"opeNo":"10","stepIdent":"STEP_1.1"}]}}
                        """
                    .getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            httpServer.start();

            var now = new java.util.concurrent.atomic.AtomicReference<>(Instant.parse("2026-12-04T00:00:00Z"));
            var mutableClock = new java.time.Clock() {
                @Override
                public java.time.ZoneId getZone() {
                    return java.time.ZoneOffset.UTC;
                }

                @Override
                public java.time.Clock withZone(java.time.ZoneId zone) {
                    return this;
                }

                @Override
                public Instant instant() {
                    return now.get();
                }
            };

            var httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();
            var deadlineFactory = new MdsDeadlineHttpRequestFactory(httpClient, Duration.ofSeconds(20), mutableClock);
            var clampedOnStep2 = new java.util.concurrent.atomic.AtomicBoolean();
            var connectElapsed = new java.util.concurrent.atomic.AtomicReference<>(Duration.ofSeconds(4));

            org.springframework.http.client.ClientHttpRequestFactory factory = (uri, method) -> {
                var delegate = deadlineFactory.createRequest(uri, method);
                if (MdsQueries.STEP_SOURCE.equals(uri.getPath())) {
                    clampedOnStep2
                        .set(MdsDeadlineHttpRequestFactory.ACTIVE_BUDGET.get().wasLastRequestClampedByDeadline());
                    return new org.springframework.http.client.AbstractClientHttpRequest() {
                        @Override
                        public org.springframework.http.HttpMethod getMethod() {
                            return delegate.getMethod();
                        }

                        @Override
                        public java.net.URI getURI() {
                            return delegate.getURI();
                        }

                        @Override
                        protected java.io.OutputStream getBodyInternal(HttpHeaders headers) {
                            return new java.io.ByteArrayOutputStream();
                        }

                        @Override
                        protected org.springframework.http.client.ClientHttpResponse executeInternal(
                                HttpHeaders headers) throws java.io.IOException {
                            now.updateAndGet(t -> t.plus(connectElapsed.get()));
                            throw new java.net.http.HttpConnectTimeoutException("HTTP connect timed out");
                        }
                    };
                }
                return delegate;
            };

            var client = RestClient.builder()
                .requestFactory(factory)
                .baseUrl("http://127.0.0.1:" + httpServer.getAddress().getPort())
                .build();
            var assembly = MdsCapabilityCatalog
                .assemble(new MdsQueries(client, false, Duration.ofSeconds(20), mutableClock));
            var adapter = new MdsMcpToolAdapter(
                    assembly.exposedExecutor(MdsCapabilityCatalog.STAGE_0_MCP_CAPABILITY_IDS), json);

            // 1. Connect timeout at 4s while 16s remain on 20s composite deadline ->
            // fails closed as sanitized INTERNAL_ERROR, NOT DEADLINE_EXCEEDED.
            assertThatThrownBy(() -> adapter.callTool(MdsCapabilityCatalog.FLOW_STEP_OVERVIEW,
                    "{\"ident\":\"FLOW_CT.1\"}", () -> mdsCredentials("mds-alice")))
                .isInstanceOf(MdsMcpToolAdapter.ToolExecutionException.class)
                .satisfies(error -> {
                    var ex = (MdsMcpToolAdapter.ToolExecutionException) error;
                    assertThat(ex.code()).isEqualTo("INTERNAL_ERROR");
                    assertThat(ex.getMessage()).isEqualTo("MDS tool execution failed");
                });
            assertThat(clampedOnStep2).isTrue();

            // 2. Connect timeout after composite deadline actually expires ->
            // DEADLINE_EXCEEDED.
            now.set(Instant.parse("2026-12-04T00:00:00Z"));
            connectElapsed.set(Duration.ofSeconds(20));
            assertThatThrownBy(() -> adapter.callTool(MdsCapabilityCatalog.FLOW_STEP_OVERVIEW,
                    "{\"ident\":\"FLOW_CT.1\"}", () -> mdsCredentials("mds-alice")))
                .isInstanceOf(MdsMcpToolAdapter.ToolExecutionException.class)
                .extracting(error -> ((MdsMcpToolAdapter.ToolExecutionException) error).code())
                .isEqualTo("DEADLINE_EXCEEDED");
        }
        finally {
            httpServer.stop(0);
        }
    }

    @Test
    void sanitizesUnexpectedHandlerDownstreamAndSerializationExceptionsWithoutLeakingSensitiveMarkers() {
        // 1. Downstream HTTP 500 with sensitive body markers -> sanitized INTERNAL_ERROR
        var assembly = MdsCapabilityCatalog.assemble(new MdsQueries(http.build()));
        var adapter = new MdsMcpToolAdapter(assembly.exposedExecutor(MdsCapabilityCatalog.STAGE_0_MCP_CAPABILITY_IDS),
                json);
        server.expect(requestTo("http://mds.test/api/EQ01/SvcGetObjectInfo"))
            .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR).contentType(MediaType.APPLICATION_JSON)
                .body("{\"debug\":\"Bearer LEAK_TOKEN_999\",\"MPERM_OP_ID\":\"LEAK_PERM_999\",\"raw\":\"RAW_BODY_999\"}"));
        assertThatThrownBy(() -> adapter.callTool(MdsCapabilityCatalog.EQUIPMENT_MASTER, "{\"ident\":\"EQP01\"}",
                () -> mdsCredentials("mds-secret-token")))
            .isInstanceOf(MdsMcpToolAdapter.ToolExecutionException.class)
            .satisfies(error -> {
                var ex = (MdsMcpToolAdapter.ToolExecutionException) error;
                assertThat(ex.code()).isEqualTo("INTERNAL_ERROR");
                assertThat(ex.getMessage()).isEqualTo("MDS tool execution failed")
                    .doesNotContain("LEAK_TOKEN_999", "LEAK_PERM_999", "RAW_BODY_999", "mds-secret-token");
            });
        server.verify();

        // 2. Unexpected runtime exception from handler & unserializable result in
        // ToolCallback -> sanitized
        // INTERNAL_ERROR
        var customCatalog = new BusinessQueryCatalog<>(List.of(BusinessQueryCatalog.Capability.<String>singleParameter(
                "test.boom", "Boom test",
                new BusinessQueryCatalog.Parameter("ident", "ident", true, java.util.regex.Pattern.compile("[A-Z0-9]+"),
                        BusinessQueryCatalog.ParameterSchema.string("^[A-Z0-9]+$", 1, 32)),
                List.of(), (cred, ident) -> {
                    throw new IllegalStateException("internal failure Bearer HANDLER_SECRET_777 MPERM_OP_ID=Secret_Op");
                })));
        var customAdapter = new MdsMcpToolAdapter(customCatalog.exposedExecutor(Set.of("test.boom")), json);

        assertThatThrownBy(() -> customAdapter.callTool("test.boom", "{\"ident\":\"A1\"}",
                () -> mdsCredentials("mds-secret-token")))
            .isInstanceOf(MdsMcpToolAdapter.ToolExecutionException.class)
            .satisfies(error -> {
                var ex = (MdsMcpToolAdapter.ToolExecutionException) error;
                assertThat(ex.code()).isEqualTo("INTERNAL_ERROR");
                assertThat(ex.getMessage()).isEqualTo("MDS tool execution failed")
                    .doesNotContain("HANDLER_SECRET_777", "Secret_Op", "mds-secret-token");
            });

        var failingMapper = org.mockito.Mockito.mock(JsonMapper.class);
        org.mockito.Mockito.when(failingMapper.writeValueAsString(org.mockito.ArgumentMatchers.any()))
            .thenAnswer(invocation -> {
                if (invocation.getArgument(0) instanceof MdsMcpToolAdapter.ToolResult) {
                    throw new RuntimeException("SERIALIZE_SECRET_888 Bearer TOKEN_888");
                }
                return json.writeValueAsString(invocation.getArgument(0));
            });
        org.mockito.Mockito.when(failingMapper.readTree(org.mockito.ArgumentMatchers.anyString()))
            .thenAnswer(invocation -> json.readTree((String) invocation.getArgument(0)));
        var okCatalog = new BusinessQueryCatalog<>(List.of(BusinessQueryCatalog.Capability.<String>singleParameter(
                "test.ser", "Ser test",
                new BusinessQueryCatalog.Parameter("ident", "ident", true, java.util.regex.Pattern.compile("[A-Z0-9]+"),
                        BusinessQueryCatalog.ParameterSchema.string("^[A-Z0-9]+$", 1, 32)),
                List.of(), (cred, ident) -> new quick.start.boot.agentplatform.core.AgentQueryResult<>(1, List.of("ok"),
                        "src", "test.ser", "detail"))));
        var serializationRegistry = new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        var serializationMetrics = new MicrometerMdsQueryMetrics(serializationRegistry, Set.of("test.ser"));
        var serAdapter = new MdsMcpToolAdapter(okCatalog.exposedExecutor(Set.of("test.ser")), failingMapper,
                serializationMetrics);
        var credentials = mdsCredentials("mds-secret-token");
        // Verify serialization failure inside callToolJson sanitizes sensitive markers.
        assertThatThrownBy(() -> serAdapter.callToolJson("test.ser", "{\"ident\":\"A1\"}", () -> credentials))
            .isInstanceOf(MdsMcpToolAdapter.ToolExecutionException.class)
            .satisfies(error -> {
                var ex = (MdsMcpToolAdapter.ToolExecutionException) error;
                assertThat(ex.code()).isEqualTo("INTERNAL_ERROR");
                assertThat(ex.getMessage()).isEqualTo("MDS tool execution failed")
                    .doesNotContain("SERIALIZE_SECRET_888", "TOKEN_888", "mds-secret-token");
            });
        assertThat(serializationRegistry.find("mds.assistant.queries")
            .tags("capability", "test.ser", "outcome", "failed")
            .counter()).isNotNull();
        assertThat(serializationRegistry.get("mds.assistant.queries")
            .tags("capability", "test.ser", "outcome", "failed")
            .counter()
            .count()).isEqualTo(1);
        assertThat(serializationRegistry.find("mds.assistant.queries")
            .tags("capability", "test.ser", "outcome", "succeeded")
            .counter()).isNull();
        assertThat(serializationRegistry.find("mds.assistant.query.results").summary()).isNull();
    }

    @Test
    void expiredBusinessCredentialsFailClosedBeforeAnyDownstreamMdsHttpCall() throws Exception {
        var httpCalls = new AtomicInteger();
        var countingClient = RestClient.builder().requestFactory((uri, method) -> {
            httpCalls.incrementAndGet();
            throw new AssertionError("Expired credentials must never trigger downstream MDS HTTP call: " + uri);
        }).baseUrl("http://mds.test").build();
        var assembly = MdsCapabilityCatalog.assemble(new MdsQueries(countingClient));
        var adapter = new MdsMcpToolAdapter(assembly.exposedExecutor(MdsCapabilityCatalog.STAGE_0_MCP_CAPABILITY_IDS),
                json);

        Instant expiresAt = Instant.now().plusMillis(80);
        var credentials = new BusinessCredentials(Map.of("Authorization", "Bearer SECRET_EXPIRED_TOKEN_123"), expiresAt,
                Set.of("Authorization"));
        while (!Instant.now().isAfter(expiresAt)) {
            Thread.sleep(15);
        }

        var supplierCalls = new AtomicInteger();
        assertThatThrownBy(
                () -> adapter.callTool(MdsCapabilityCatalog.EQUIPMENT_MASTER, "{\"ident\":\"EQP01\"}", () -> {
                    supplierCalls.incrementAndGet();
                    return credentials;
                }))
            .isInstanceOf(MdsMcpToolAdapter.ToolExecutionException.class)
            .satisfies(error -> {
                var ex = (MdsMcpToolAdapter.ToolExecutionException) error;
                assertThat(ex.code()).isEqualTo("EXPIRED_MDS_CREDENTIAL");
                assertThat(ex.getMessage()).doesNotContain("SECRET_EXPIRED_TOKEN_123", "Authorization", "Bearer");
            });
        assertThat(supplierCalls).hasValue(1);
        assertThat(httpCalls).hasValue(0);
    }

    @Test
    void recordsLowCardinalityMetricsAndEmitsStructuredJsonErrorCodesThroughToolCallback() {
        var assembly = MdsCapabilityCatalog.assemble(new MdsQueries(http.build()));
        var registry = new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        var metrics = new MicrometerMdsQueryMetrics(registry, assembly.metadata().capabilityIds());
        var adapter = new MdsMcpToolAdapter(assembly.exposedExecutor(MdsCapabilityCatalog.STAGE_0_MCP_CAPABILITY_IDS),
                json, metrics);

        server.expect(requestTo("http://mds.test/api/EQ01/SvcGetObjectInfo"))
            .andRespond(withSuccess(
                    "{\"code\":0,\"body\":{\"ident\":\"EQP01\",\"fabIdent\":\"FAB_A\",\"eqpKind\":\"Normal\",\"curSetupState\":\"Deployed\"}}",
                    MediaType.APPLICATION_JSON));
        var ok = adapter.callToolJson(MdsCapabilityCatalog.EQUIPMENT_MASTER, "{\"ident\":\"EQP01\"}",
                () -> mdsCredentials("tok-ok"));
        assertThat(json.readTree(ok).path("total").asInt()).isEqualTo(1);
        server.verify();
        server.reset();

        server.expect(requestTo("http://mds.test/api/EQ01/SvcGetObjectInfo"))
            .andRespond(withStatus(HttpStatus.FORBIDDEN));
        assertThatThrownBy(() -> adapter.callTool(MdsCapabilityCatalog.EQUIPMENT_MASTER, "{\"ident\":\"EQP01\"}",
                () -> mdsCredentials("tok-denied")))
            .isInstanceOf(MdsMcpToolAdapter.ToolExecutionException.class)
            .extracting(error -> ((MdsMcpToolAdapter.ToolExecutionException) error).code())
            .isEqualTo("ACCESS_DENIED");

        assertThatThrownBy(() -> adapter.callTool("unregistered.tool", "{}", () -> mdsCredentials("tok-ok")))
            .isInstanceOf(MdsMcpToolAdapter.ToolExecutionException.class)
            .extracting(error -> ((MdsMcpToolAdapter.ToolExecutionException) error).code())
            .isEqualTo("UNSUPPORTED_TOOL");

        // ToolCallback wire error must carry machine-parseable JSON {"code","message"}.
        var eqpCallback = java.util.Arrays.stream(adapter.toolCallbacks())
            .filter(cb -> MdsCapabilityCatalog.EQUIPMENT_MASTER.equals(cb.getToolDefinition().name()))
            .findFirst()
            .orElseThrow();
        assertThatThrownBy(() -> eqpCallback.call("{\"ident\":\"EQP01\"}", null))
            .isInstanceOf(IllegalStateException.class)
            .satisfies(error -> {
                var parsed = json.readTree(error.getMessage());
                assertThat(parsed.path("code").asString()).isEqualTo("INTERNAL_ERROR");
                assertThat(parsed.path("message").asString()).isEqualTo("MDS tool execution failed");
            });

        assertThat(registry.get("mds.assistant.queries")
            .tag("capability", MdsCapabilityCatalog.EQUIPMENT_MASTER)
            .tag("intent", "business_query")
            .tag("source_group", "equipment")
            .tag("outcome", "succeeded")
            .counter()
            .count()).isEqualTo(1);
        assertThat(registry.get("mds.assistant.queries")
            .tag("capability", MdsCapabilityCatalog.EQUIPMENT_MASTER)
            .tag("intent", "business_query")
            .tag("outcome", "denied")
            .counter()
            .count()).isEqualTo(1);
        assertThat(registry.get("mds.assistant.queries")
            .tag("capability", "unknown")
            .tag("intent", "unknown")
            .tag("outcome", "rejected")
            .counter()
            .count()).isEqualTo(1);
        server.verify();
    }

    private static BusinessCredentials mdsCredentials(String token) {
        return new BusinessCredentials(Map.of("Authorization", "Bearer " + token), Instant.now().plusSeconds(60),
                Set.of("Authorization"));
    }

}
