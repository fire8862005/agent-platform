package quick.start.boot.agentplatform.core;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BusinessQueryCatalogTest {

    @Test
    void exposesImmutableCapabilityMetadataWithoutHandlersOrValidators() {
        var catalog = new BusinessQueryCatalog<>(List
            .of(new BusinessQueryCatalog.Capability<String>("orders.detail", "Order details",
                    List.of(new BusinessQueryCatalog.Parameter("ident", "Order identifier", true,
                            Pattern.compile("O[0-9]{1,8}")),
                            new BusinessQueryCatalog.Parameter("state", "Optional order state", false,
                                    Pattern.compile("Open|Closed"))),
                    List.of("lookup an order by its identifier"),
                    (credential, args) -> new AgentQueryResult<>(0, List.of(), "orders", "orders.detail", "detail"))));

        var description = catalog.descriptions().getFirst();

        assertThat(description.id()).isEqualTo("orders.detail");
        assertThat(description.description()).isEqualTo("Order details");
        assertThat(description.routingHints()).containsExactly("lookup an order by its identifier");
        assertThat(description.parameters()).containsExactly(
                new BusinessQueryCatalog.ParameterDescription("ident", "Order identifier", true),
                new BusinessQueryCatalog.ParameterDescription("state", "Optional order state", false));
        assertThatThrownBy(() -> description.routingHints().add("extra"))
            .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void describesEveryCapabilityParameterForPlannerRouting() {
        var catalog = new BusinessQueryCatalog<>(List.of(
                new BusinessQueryCatalog.Capability<String>("orders.detail", "Order details",
                        List.of(new BusinessQueryCatalog.Parameter("ident", "Order identifier", true,
                                Pattern.compile("O[0-9]{1,8}")),
                                new BusinessQueryCatalog.Parameter(
                                        "state", "Optional order state", false, Pattern.compile("Open|Closed"))),
                        List.of("lookup an order by its identifier"),
                        (credential, args) -> new AgentQueryResult<>(0, List.of(), "orders", "orders.detail",
                                "detail")),
                new BusinessQueryCatalog.Capability<String>("orders.count", "Count visible orders", List.of(),
                        List.of(), (credential, args) -> new AgentQueryResult<>(0, List.of(), "orders", "orders.count",
                                "table"))));

        var description = catalog.plannerDescription();

        assertThat(description).contains("orders.detail", "ident (required)", "state (optional)", "orders.count",
                "routing hints: lookup an order by its identifier", "parameters: none");
    }

    @Test
    void validatesAgainstTheCatalogBeforeAcquiringIdentityOrCallingTheHandler() {
        var calls = new AtomicInteger();
        var catalog = new BusinessQueryCatalog<>(
                List.of(BusinessQueryCatalog.Capability.<String>singleParameter("orders.detail", "Order details",
                        new BusinessQueryCatalog.Parameter("ident", "Order identifier", true,
                                Pattern.compile("O[0-9]{1,8}")),
                        List.of("lookup an order by its identifier"), (credential, ident) -> new AgentQueryResult<>(1,
                                List.of(credential + ":" + ident), "orders", "orders.detail", "detail"))));
        java.util.function.Supplier<String> identity = () -> {
            calls.incrementAndGet();
            return "calling-user";
        };

        for (var plan : List.of(new BusinessQueryCatalog.Plan("https://example.invalid", Map.of()),
                new BusinessQueryCatalog.Plan("orders.detail", Map.of()),
                new BusinessQueryCatalog.Plan("orders.detail", Map.of("ident", "../example")),
                new BusinessQueryCatalog.Plan("orders.detail", Map.of("ident", "O12", "role", "admin")))) {
            assertThatThrownBy(() -> catalog.execute(plan, identity))
                .isInstanceOf(BusinessQueryCatalog.InvalidPlan.class);
        }
        assertThat(calls).hasValue(0);
        var result = catalog.execute(new BusinessQueryCatalog.Plan("orders.detail", Map.of("ident", "O12")), identity);
        assertThat(result.rows()).isEqualTo(List.of("calling-user:O12"));
        assertThat(calls).hasValue(1);
    }

}
