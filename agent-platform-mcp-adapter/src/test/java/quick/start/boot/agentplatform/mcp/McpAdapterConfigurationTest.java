package quick.start.boot.agentplatform.mcp;

import java.net.URI;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.oauth2.jwt.Jwt;
import static org.assertj.core.api.Assertions.*;

class McpAdapterConfigurationTest {

    private McpAdapterProperties production(URI broker) {
        return new McpAdapterProperties(McpAdapterProperties.Mode.PRODUCTION, "orders-api", Set.of("Authorization"),
                Path.of("this-local-file-must-not-be-read"), URI.create("https://id.example"), "orders-mcp", broker,
                "service-secret");
    }

    @Test
    void productionCreatesHttpResolverWithoutReadingLocalFile() {
        var properties = production(URI.create("https://credentials.example/resolve"));
        assertThat(new McpSpringSecurityConfiguration(properties).businessCredentialResolver(properties))
            .isInstanceOf(HttpBusinessCredentialResolver.class);
        assertThat(properties.toString()).doesNotContain("service-secret");
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = { "http://credentials.example", "https://user@credentials.example",
            "https://credentials.example?secret=x", "https://credentials.example#fragment", "https:/broken" })
    void defaultProductionBrokerRejectsInsecureOrMissingEndpoint(String endpoint) {
        assertThatThrownBy(() -> new McpSpringSecurityConfiguration(production(null))
            .businessCredentialResolver(production(endpoint == null ? null : URI.create(endpoint))))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("HTTPS");
    }

    @Test
    void missingModeLocalFileOrIssuerPreventsStartup() {
        assertThatThrownBy(() -> new McpAdapterProperties(null, "orders-api", Set.of("Authorization"), null, null, null,
                null, null))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("mode");
        assertThatThrownBy(() -> new McpAdapterProperties(McpAdapterProperties.Mode.LOCAL, "orders-api",
                Set.of("Authorization"), null, null, null, null, null))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("file");
        assertThatThrownBy(() -> new McpAdapterProperties(McpAdapterProperties.Mode.PRODUCTION, "orders-api",
                Set.of("Authorization"), null, URI.create("http://id.example"), "orders-mcp", null, null))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("HTTPS");
    }

    @Test
    void tokensWithoutExpiryOrNotYetValidAreRejected() {
        var validator = McpAdapterConfiguration.jwtValidator("https://id.example", "orders-mcp");
        var noExpiry = Jwt.withTokenValue("test")
            .header("alg", "RS256")
            .issuer("https://id.example")
            .subject("alice")
            .audience(java.util.List.of("orders-mcp"))
            .build();
        assertThat(validator.validate(noExpiry).hasErrors()).isTrue();
        var future = Jwt.withTokenValue("test")
            .header("alg", "RS256")
            .issuer("https://id.example")
            .subject("alice")
            .audience(java.util.List.of("orders-mcp"))
            .notBefore(Instant.now().plusSeconds(300))
            .expiresAt(Instant.now().plusSeconds(600))
            .build();
        assertThat(validator.validate(future).hasErrors()).isTrue();
    }

}
