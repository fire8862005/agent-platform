package quick.start.boot.agentplatform.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.oauth2.server.resource.introspection.BadOpaqueTokenException;
import static org.assertj.core.api.Assertions.*;

class LocalDelegationStoreTest {

    @TempDir
    Path directory;

    private final ObjectMapper json = new ObjectMapper();

    private Map<String, Object> entry(String resource, String subject, Instant expiry) {
        return Map.of("tokenHash", LocalDelegationStore.tokenHash("mcp-token"), "subject", subject, "resource",
                resource, "headers", Map.of("Authorization", "Bearer business-token"), "expiresAt", expiry.toString());
    }

    @Test
    void credentialsAreRevocableAndNeverPrinted() throws Exception {
        Path file = directory.resolve("delegations.json");
        json.writeValue(file.toFile(), List.of(entry("orders-api", "alice", Instant.now().plusSeconds(60))));
        var store = new LocalDelegationStore(file, json, "orders-api", Set.of("Authorization"));
        var principal = store.introspect("mcp-token");
        assertThat(principal.getName()).isEqualTo("alice");
        assertThat(principal.toString()).doesNotContain("business-token", "mcp-token");
        Files.writeString(file, "[]");
        assertThatThrownBy(() -> store.introspect("mcp-token")).isInstanceOf(BadOpaqueTokenException.class);
        Files.delete(file);
        assertThatThrownBy(() -> store.introspect("mcp-token")).isInstanceOf(BadOpaqueTokenException.class)
            .hasNoCause();
    }

    @Test
    void wrongResourceSubjectExpiryAndMalformedFileFailClosed() throws Exception {
        Path file = directory.resolve("delegations.json");
        Files.writeString(file, "secret malformed business-token");
        var store = new LocalDelegationStore(file, json, "orders-api", Set.of("Authorization"));
        assertThatThrownBy(() -> store.introspect("mcp-token")).hasMessage("Invalid or expired delegation")
            .hasNoCause();
        for (var entry : List.of(entry("another-api", "alice", Instant.now().plusSeconds(60)),
                entry("orders-api", "", Instant.now().plusSeconds(60)),
                entry("orders-api", "alice", Instant.now().minusSeconds(1)))) {
            json.writeValue(file.toFile(), List.of(entry));
            assertThatThrownBy(() -> store.introspect("mcp-token")).isInstanceOf(BadOpaqueTokenException.class)
                .hasNoCause();
        }
        assertThatThrownBy(() -> new LocalDelegationStore(directory.resolve("missing"), json, "orders-api",
                Set.of("Authorization")))
            .isInstanceOf(IllegalArgumentException.class);
    }

}
