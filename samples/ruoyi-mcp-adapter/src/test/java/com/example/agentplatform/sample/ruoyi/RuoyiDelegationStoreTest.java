package com.example.agentplatform.sample.ruoyi;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.security.oauth2.server.resource.introspection.BadOpaqueTokenException;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RuoyiDelegationStoreTest {

    @TempDir
    Path directory;

    private final ObjectMapper json = new ObjectMapper();

    @Test
    void deletedOrRevokedDelegationsFailOnTheNextRequest() throws Exception {
        Path file = directory.resolve("delegations.json");
        json.writeValue(file.toFile(), List
            .of(DelegationTestSupport.entry("mcp-token", "alice", "business-token", Instant.now().plusSeconds(60))));
        var store = new RuoyiDelegationStore(file, json);
        assertThat(store.introspect("mcp-token").getName()).isEqualTo("alice");
        assertThat(store.introspect("mcp-token").toString()).doesNotContain("business-token", "mcp-token");
        Files.writeString(file, "[]");
        assertThatThrownBy(() -> store.introspect("mcp-token")).isInstanceOf(BadOpaqueTokenException.class);
        Files.delete(file);
        assertThatThrownBy(() -> store.introspect("mcp-token")).isInstanceOf(BadOpaqueTokenException.class)
            .hasNoCause();
    }

    @Test
    void invalidOrIncompleteDelegationIsRejectedWithoutLeakingFileContents() throws Exception {
        Path file = directory.resolve("delegations.json");
        Files.writeString(file, "secret malformed business-token");
        var store = new RuoyiDelegationStore(file, json);
        assertThatThrownBy(() -> store.introspect("mcp-token")).isInstanceOf(BadOpaqueTokenException.class)
            .hasNoCause()
            .hasMessage("Invalid or expired delegation");
        var entry = new java.util.HashMap<>(
                DelegationTestSupport.entry("mcp-token", "", "business-token", Instant.now().plusSeconds(60)));
        json.writeValue(file.toFile(), List.of(entry));
        assertThatThrownBy(() -> store.introspect("mcp-token")).isInstanceOf(BadOpaqueTokenException.class);
        entry.put("subject", "alice");
        entry.put("authorization", "");
        json.writeValue(file.toFile(), List.of(entry));
        assertThatThrownBy(() -> store.introspect("mcp-token")).isInstanceOf(BadOpaqueTokenException.class);
    }

    @Test
    void missingStoreOrUntrustedToolContextCannotSupplyBusinessCredentials() {
        assertThatThrownBy(() -> new RuoyiDelegationStore(directory.resolve("missing"), json))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RuoyiCredentials.from(null)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> RuoyiCredentials.from(new ToolContext(Map.of("authorization", "Bearer forged"))))
            .isInstanceOf(IllegalStateException.class);
        assertThat(new RuoyiCredentials("Bearer secret", "client").toString()).doesNotContain("secret");
        assertThatThrownBy(() -> new RuoyiCredentials("Bearer secret", " "))
            .isInstanceOf(IllegalArgumentException.class);
    }

}
