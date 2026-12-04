package quick.start.boot.agentplatform.core.contract;

import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import quick.start.boot.agentplatform.core.AgentQueryResult;
import quick.start.boot.agentplatform.core.BusinessQueryCatalog;
import quick.start.boot.agentplatform.core.CapabilityPromptRenderer;
import quick.start.boot.agentplatform.core.RenderedCandidates;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 跨包 API 与装配边界验证：证明外部调用方无法获取 raw handler、无法调用无 scope execute、无法伪造 RenderedCandidates。 */
class BusinessQueryCatalogBoundaryTest {

    @Test
    void publicApiExposesNoRawHandlerAccessorAndNoUnscopedCatalogExecute() {
        var catalogMethods = Arrays.stream(BusinessQueryCatalog.class.getMethods())
            .map(method -> method.getName())
            .toList();
        assertThat(catalogMethods).doesNotContain("capabilities", "execute", "plannerDescription");

        var capabilityMethods = Arrays.stream(BusinessQueryCatalog.Capability.class.getMethods())
            .map(method -> method.getName())
            .toList();
        assertThat(capabilityMethods).doesNotContain("handler");
    }

    @Test
    void renderedCandidatesCannotBeConstructedOutsideCorePackageAndIsImmutable() {
        var publicConstructors = Arrays.stream(RenderedCandidates.class.getDeclaredConstructors())
            .filter(ctor -> Modifier.isPublic(ctor.getModifiers()) || Modifier.isProtected(ctor.getModifiers()))
            .toList();
        assertThat(publicConstructors).isEmpty();

        var catalog = sampleCatalog();
        var rendered = new CapabilityPromptRenderer().renderFull(catalog.descriptions());
        assertThat(rendered.includedIds()).containsExactly("orders.detail");
        assertThatThrownBy(() -> rendered.includedIds().add("orders.other"))
            .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void exposedExecutorFailsFastOnNullBlankOrUnknownIdsAndFreezesInputSet() {
        var catalog = sampleCatalog();

        assertThatThrownBy(() -> catalog.exposedExecutor(null)).isInstanceOf(NullPointerException.class);

        var withNull = new HashSet<String>();
        withNull.add(null);
        assertThatThrownBy(() -> catalog.exposedExecutor(withNull)).isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> catalog.exposedExecutor(Set.of("   "))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> catalog.exposedExecutor(Set.of("orders.unknown")))
            .isInstanceOf(IllegalArgumentException.class);

        var mutable = new HashSet<>(Set.of("orders.detail"));
        var executor = catalog.exposedExecutor(mutable);
        mutable.clear();
        assertThat(executor.descriptions()).extracting(BusinessQueryCatalog.CapabilityDescription::id)
            .containsExactly("orders.detail");
        assertThatThrownBy(() -> executor.descriptions().clear()).isInstanceOf(UnsupportedOperationException.class);
    }

    private static BusinessQueryCatalog<String> sampleCatalog() {
        return new BusinessQueryCatalog<>(List
            .of(BusinessQueryCatalog.Capability.<String>singleParameter("orders.detail", "Order details",
                    new BusinessQueryCatalog.Parameter("ident", "Order identifier", true, Pattern.compile("O[0-9]+")),
                    List.of(), (credential, ident) -> new AgentQueryResult<>(1, List.of(ident), "orders",
                            "orders.detail", "detail"))));
    }

}
