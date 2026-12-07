package quick.start.boot.mdsassistant;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import quick.start.boot.agentplatform.core.BusinessQueryCatalog;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 从重构前的公开目录固定契约，通过真实受限执行器验证全部能力的入站边界。 */
class MdsQueryContractCompatibilityTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static JsonNode baseline() {
        try (var input = MdsQueryContractCompatibilityTest.class
            .getResourceAsStream("/mds-query-contract-baseline.json")) {
            return JSON.readTree(input);
        }
        catch (java.io.IOException error) {
            throw new java.io.UncheckedIOException(error);
        }
    }

    @Test
    void allDescriptionsSchemasRoutingHintsAndKindsRemainCompatible() {
        var metadata = MdsCapabilityCatalog.assemble(mock(MdsQueries.class)).metadata();
        var oldIds = new java.util.HashSet<String>();
        baseline().path("descriptions").forEach(entry -> oldIds.add(entry.path("id").asString()));
        var descriptions = metadata.descriptions().stream().filter(entry -> oldIds.contains(entry.id())).toList();
        var kinds = new LinkedHashMap<String, String>();
        descriptions.forEach(description -> kinds.put(description.id(), metadata.meta(description.id()).kind()));
        JsonNode actual = JSON.valueToTree(Map.of("descriptions", descriptions, "kinds", kinds));
        assertThat(actual).isEqualTo(baseline());
    }

    static Stream<Arguments> invalidRequests() {
        JsonNode descriptions = JSON
            .valueToTree(MdsCapabilityCatalog.assemble(mock(MdsQueries.class)).metadata().descriptions());
        return java.util.stream.StreamSupport.stream(descriptions.spliterator(), false).flatMap(description -> {
            var args = new LinkedHashMap<String, String>();
            for (var parameter : description.path("parameters")) {
                var name = parameter.path("name").asString();
                var pattern = parameter.path("schema").path("pattern");
                args.put(name, name.equals("objectType") ? "equipment"
                        : !pattern.isString() || Pattern.matches(pattern.asString(), "OBJECT") ? "OBJECT" : "OBJECT.0");
            }
            var extra = new LinkedHashMap<>(args);
            extra.put("unexpected", "value");
            var badIdent = new LinkedHashMap<>(args);
            badIdent.put("ident", "../../escape");
            return Stream.of(Arguments.of(description.path("id").asString(), Map.<String, String>of()),
                    Arguments.of(description.path("id").asString(), extra),
                    Arguments.of(description.path("id").asString(), badIdent));
        });
    }

    @ParameterizedTest
    @MethodSource("invalidRequests")
    void allCapabilitiesRejectInvalidInputBeforeCredentialsOrQueries(String capability, Map<String, String> args) {
        var queries = mock(MdsQueries.class);
        var executor = MdsCapabilityCatalog.assemble(queries).exposedExecutor(Set.of(capability));
        clearInvocations(queries);
        var issued = new AtomicInteger();
        assertThatThrownBy(() -> executor.execute(new BusinessQueryCatalog.Plan(capability, args), () -> {
            issued.incrementAndGet();
            return "should-not-be-issued";
        })).isInstanceOfAny(BusinessQueryCatalog.InvalidPlan.class, MdsObjectType.InvalidIdentException.class);
        assertThat(issued).hasValue(0);
        verifyNoInteractions(queries);
    }

    @Test
    void unsupportedReplyDescribesTheRegisteredRangeIncludingOldAndNewCapabilities() {
        var queries = mock(MdsQueries.class);
        var business = new MdsBusinessQuery(queries, (catalog, message, history) -> ProposalFixtures.unsupported());
        clearInvocations(queries);
        assertThatThrownBy(() -> business.run("unsupported", () -> {
            throw new AssertionError("credentials");
        }, List.of(), null, id -> {
            throw new AssertionError("authorization");
        })).isInstanceOf(MdsBusinessQuery.Notice.class).satisfies(error -> {
            for (var entry : baseline().path("descriptions")) {
                assertThat(error.getMessage()).contains(entry.path("id").asString(),
                        entry.path("description").asString());
            }
        });
        verifyNoInteractions(queries);
    }

}
