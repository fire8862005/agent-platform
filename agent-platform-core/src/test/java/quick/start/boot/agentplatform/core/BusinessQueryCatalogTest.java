package quick.start.boot.agentplatform.core;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BusinessQueryCatalogTest {

    @Test
    void exposesImmutableCapabilityMetadataWithNeutralParameterSchemaAndNoHandlers() {
        var identSchema = BusinessQueryCatalog.ParameterSchema.string("^O[0-9]{1,8}$", 2, 9);
        var stateSchema = BusinessQueryCatalog.ParameterSchema.stringEnum(List.of("Open", "Closed"));
        var catalog = new BusinessQueryCatalog<>(List
            .of(new BusinessQueryCatalog.Capability<String>("orders.detail", "Order details",
                    List.of(new BusinessQueryCatalog.Parameter("ident", "Order identifier", true,
                            Pattern.compile("O[0-9]{1,8}"), identSchema),
                            new BusinessQueryCatalog.Parameter("state", "Optional order state", false,
                                    Pattern.compile("Open|Closed"), stateSchema)),
                    List.of("lookup an order by its identifier"),
                    (credential, args) -> new AgentQueryResult<>(0, List.of(), "orders", "orders.detail", "detail"))));

        var description = catalog.descriptions().getFirst();

        assertThat(description.id()).isEqualTo("orders.detail");
        assertThat(description.description()).isEqualTo("Order details");
        assertThat(description.routingHints()).containsExactly("lookup an order by its identifier");
        assertThat(description.parameters()).containsExactly(
                new BusinessQueryCatalog.ParameterDescription("ident", "Order identifier", true, identSchema),
                new BusinessQueryCatalog.ParameterDescription("state", "Optional order state", false, stateSchema));
        assertThatThrownBy(() -> description.routingHints().add("extra"))
            .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> description.parameters().get(1).schema().allowedValues().add("Pending"))
            .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void defaultParameterConstructorDoesNotBlindlyCopyJavaRegexIntoNeutralSchema() {
        var catalog = new BusinessQueryCatalog<>(List
            .of(BusinessQueryCatalog.Capability.<String>singleParameter("orders.detail", "Order details",
                    new BusinessQueryCatalog.Parameter("ident", "Order identifier", true,
                            Pattern.compile("O[0-9]{1,8}")),
                    List.of(),
                    (credential, ident) -> new AgentQueryResult<>(0, List.of(), "orders", "orders.detail", "detail"))));

        var schema = catalog.descriptions().getFirst().parameters().getFirst().schema();

        assertThat(schema.type()).isEqualTo("string");
        assertThat(schema.pattern()).isNull();
        assertThat(schema.allowedValues()).isEmpty();
    }

    @Test
    void parameterSchemaConstraintsAreEnforcedBeforeCredentialsEvenWhenFormatIsBroad() {
        for (var schema : List.of(BusinessQueryCatalog.ParameterSchema.stringEnum(List.of("OK")),
                BusinessQueryCatalog.ParameterSchema.string(null, 1, 2),
                BusinessQueryCatalog.ParameterSchema.string("^[A-Z]+$", 1, 10))) {
            var credentialCalls = new AtomicInteger();
            var handlerCalls = new AtomicInteger();
            var parameter = new BusinessQueryCatalog.Parameter("ident", "Audit identifier", true, Pattern.compile(".*"),
                    schema);
            var catalog = new BusinessQueryCatalog<String>(List.of(BusinessQueryCatalog.Capability
                .singleParameter("audit.read", "Audit", parameter, List.of(), (credential, value) -> {
                    handlerCalls.incrementAndGet();
                    return new AgentQueryResult<>(0, List.of(), "audit", "audit.read", "table");
                })));
            var rendered = new CapabilityPromptRenderer().renderFull(catalog.descriptions(), String::length, 10_000);
            assertThatThrownBy(() -> catalog.plannerExecutor()
                .execute(new BusinessQueryCatalog.Plan("audit.read", Map.of("ident", "bad")), rendered, () -> {
                    credentialCalls.incrementAndGet();
                    return "token";
                })).isInstanceOf(BusinessQueryCatalog.InvalidPlan.class)
                .extracting(error -> ((BusinessQueryCatalog.InvalidPlan) error).code())
                .isEqualTo("INVALID_PARAMETER");
            assertThat(credentialCalls).hasValue(0);
            assertThat(handlerCalls).hasValue(0);
        }
    }

    @Test
    void parameterSchemaRejectsUnsupportedNonStringTypesToPreventSchemaExecutionDrift() {
        for (var unsupportedType : java.util.Arrays.asList(null, "", "  ", "integer", "number", "boolean", "object")) {
            assertThatThrownBy(
                    () -> new BusinessQueryCatalog.ParameterSchema(unsupportedType, null, List.of(), null, null))
                .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void rendersFullAndSubsetCandidatesWithinBudgetAndEnforcesPlannerScopeBeforeParametersAndCredentials() {
        var credentialCalls = new AtomicInteger();
        var handlerCalls = new AtomicInteger();
        var catalog = new BusinessQueryCatalog<>(
                List.of(BusinessQueryCatalog.Capability.<String>singleParameter("orders.detail", "Order details",
                        new BusinessQueryCatalog.Parameter("ident", "Order identifier", true,
                                Pattern.compile("O[0-9]{1,8}")),
                        List.of("lookup an order by its identifier"), (credential, ident) -> {
                            handlerCalls.incrementAndGet();
                            return new AgentQueryResult<>(1, List.of(credential + ":" + ident), "orders",
                                    "orders.detail", "detail");
                        }),
                        new BusinessQueryCatalog.Capability<String>("orders.secret", "Restricted order report",
                                List.of(new BusinessQueryCatalog.Parameter("ident", "Required secret ident", true,
                                        Pattern.compile("S[0-9]+"))),
                                List.of(), (credential, args) -> {
                                    handlerCalls.incrementAndGet();
                                    return new AgentQueryResult<>(1, List.of("secret"), "orders", "orders.secret",
                                            "detail");
                                })));
        var renderer = new CapabilityPromptRenderer();
        var rendered = renderer.renderSubset(catalog.descriptions(), List.of("orders.detail"), String::length, 10_000);
        var executor = catalog.plannerExecutor();
        Supplier<String> identity = () -> {
            credentialCalls.incrementAndGet();
            return "calling-user";
        };

        assertThat(rendered.promptText()).contains("orders.detail", "ident (required)").doesNotContain("orders.secret");
        assertThat(rendered.includedIds()).containsExactly("orders.detail");

        // Zero-oracle: unrendered capability with missing/bad parameter fails at scope
        // gate, not MISSING_PARAMETER.
        assertThatThrownBy(
                () -> executor.execute(new BusinessQueryCatalog.Plan("orders.secret", Map.of()), rendered, identity))
            .isInstanceOf(BusinessQueryCatalog.InvalidPlan.class)
            .extracting(error -> ((BusinessQueryCatalog.InvalidPlan) error).code())
            .isEqualTo("UNKNOWN_CAPABILITY");

        // Null or empty rendered candidates must be rejected before parameter checks or
        // credentials.
        assertThatThrownBy(() -> executor
            .execute(new BusinessQueryCatalog.Plan("orders.detail", Map.of("ident", "O12")), null, identity))
            .isInstanceOf(BusinessQueryCatalog.InvalidPlan.class)
            .extracting(error -> ((BusinessQueryCatalog.InvalidPlan) error).code())
            .isEqualTo("UNKNOWN_CAPABILITY");
        var emptyRendered = new RenderedCandidates("", List.of(), 0);
        assertThatThrownBy(() -> executor
            .execute(new BusinessQueryCatalog.Plan("orders.detail", Map.of("ident", "O12")), emptyRendered, identity))
            .isInstanceOf(BusinessQueryCatalog.InvalidPlan.class)
            .extracting(error -> ((BusinessQueryCatalog.InvalidPlan) error).code())
            .isEqualTo("UNKNOWN_CAPABILITY");

        // Invalid parameters on an included capability fail before credentials or
        // handler.
        for (var plan : List.of(new BusinessQueryCatalog.Plan("https://example.invalid", Map.of()),
                new BusinessQueryCatalog.Plan("orders.detail", Map.of()),
                new BusinessQueryCatalog.Plan("orders.detail", Map.of("ident", "../example")),
                new BusinessQueryCatalog.Plan("orders.detail", Map.of("ident", "O12", "role", "admin")))) {
            assertThatThrownBy(() -> executor.execute(plan, rendered, identity))
                .isInstanceOf(BusinessQueryCatalog.InvalidPlan.class);
        }
        assertThat(credentialCalls).hasValue(0);
        assertThat(handlerCalls).hasValue(0);

        var result = executor.execute(new BusinessQueryCatalog.Plan("orders.detail", Map.of("ident", "O12")), rendered,
                identity);
        assertThat(result.rows()).isEqualTo(List.of("calling-user:O12"));
        assertThat(credentialCalls).hasValue(1);
        assertThat(handlerCalls).hasValue(1);
    }

    @Test
    void exposedExecutorFreezesSubsetEnforcesScopeBeforeParametersAndSupportsEmptyDisabledScope() {
        var credentialCalls = new AtomicInteger();
        var handlerCalls = new AtomicInteger();
        var catalog = new BusinessQueryCatalog<>(
                List.of(BusinessQueryCatalog.Capability.<String>singleParameter(
                        "orders.detail", "Order details", new BusinessQueryCatalog.Parameter("ident",
                                "Order identifier", true, Pattern.compile("O[0-9]{1,8}")),
                        List.of(), (credential, ident) -> {
                            handlerCalls.incrementAndGet();
                            return new AgentQueryResult<>(1, List.of(credential + ":" + ident), "orders",
                                    "orders.detail", "detail");
                        }),
                        BusinessQueryCatalog.Capability.<String>singleParameter(
                                "orders.internal", "Internal order details", new BusinessQueryCatalog.Parameter("ident",
                                        "Internal ident", true, Pattern.compile("I[0-9]+")),
                                List.of(), (credential, ident) -> {
                                    handlerCalls.incrementAndGet();
                                    return new AgentQueryResult<>(1, List.of("internal"), "orders", "orders.internal",
                                            "detail");
                                })));
        Supplier<String> identity = () -> {
            credentialCalls.incrementAndGet();
            return "mcp-user";
        };

        var mutableScope = new HashSet<>(Set.of("orders.detail"));
        var exposed = catalog.exposedExecutor(mutableScope);
        mutableScope.add("orders.internal");

        assertThat(exposed.descriptions()).extracting(BusinessQueryCatalog.CapabilityDescription::id)
            .containsExactly("orders.detail");

        // Zero-oracle: registered-but-unexposed capability with missing parameter fails
        // at scope gate.
        assertThatThrownBy(() -> exposed.execute(new BusinessQueryCatalog.Plan("orders.internal", Map.of()), identity))
            .isInstanceOf(BusinessQueryCatalog.InvalidPlan.class)
            .extracting(error -> ((BusinessQueryCatalog.InvalidPlan) error).code())
            .isEqualTo("UNKNOWN_CAPABILITY");
        assertThat(credentialCalls).hasValue(0);
        assertThat(handlerCalls).hasValue(0);

        // Empty exposed set is a valid all-disabled fail-closed executor.
        var disabled = catalog.exposedExecutor(Set.of());
        assertThat(disabled.descriptions()).isEmpty();
        assertThatThrownBy(() -> disabled.execute(new BusinessQueryCatalog.Plan("orders.detail", Map.of()), identity))
            .isInstanceOf(BusinessQueryCatalog.InvalidPlan.class)
            .extracting(error -> ((BusinessQueryCatalog.InvalidPlan) error).code())
            .isEqualTo("UNKNOWN_CAPABILITY");
        assertThat(credentialCalls).hasValue(0);
        assertThat(handlerCalls).hasValue(0);

        // Allowed capability still validates parameters before credential resolution.
        assertThatThrownBy(() -> exposed.execute(new BusinessQueryCatalog.Plan("orders.detail", Map.of()), identity))
            .isInstanceOf(BusinessQueryCatalog.InvalidPlan.class)
            .extracting(error -> ((BusinessQueryCatalog.InvalidPlan) error).code())
            .isEqualTo("MISSING_PARAMETER");
        assertThat(credentialCalls).hasValue(0);
        assertThat(handlerCalls).hasValue(0);

        var ok = exposed.execute(new BusinessQueryCatalog.Plan("orders.detail", Map.of("ident", "O99")), identity);
        assertThat(ok.rows()).isEqualTo(List.of("mcp-user:O99"));
        assertThat(credentialCalls).hasValue(1);
        assertThat(handlerCalls).hasValue(1);
    }

    @Test
    void fullPromptRenderingFailsClosedWhenOverBudgetInsteadOfSilentlyTruncating() {
        var catalog = new BusinessQueryCatalog<>(List.of(
                new BusinessQueryCatalog.Capability<String>("orders.detail", "Order details", List.of(), List.of(),
                        (credential, args) -> new AgentQueryResult<>(0, List.of(), "orders", "orders.detail",
                                "detail")),
                new BusinessQueryCatalog.Capability<String>("orders.count", "Count visible orders", List.of(),
                        List.of(), (credential, args) -> new AgentQueryResult<>(0, List.of(), "orders", "orders.count",
                                "table"))));
        var renderer = new CapabilityPromptRenderer();

        assertThatThrownBy(() -> renderer.renderFull(catalog.descriptions(), String::length, 10))
            .isInstanceOf(CapabilityPromptRenderer.BudgetExceededException.class);
        assertThatThrownBy(() -> renderer.renderFull(catalog.descriptions(), text -> -1, 1000))
            .isInstanceOf(IllegalStateException.class);
    }

}
