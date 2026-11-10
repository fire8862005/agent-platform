package quick.start.boot.agentplatform.sample.ruoyi;

import com.fasterxml.jackson.databind.ObjectMapper;
import quick.start.boot.agentplatform.mcp.LocalDelegationStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

final class DelegationTestSupport {

    static final String TOKEN = "sample-mcp-alice-token";

    static Map<String, Object> entry(String mcpToken, String subject, String businessToken, Instant expiry) {
        return Map.of("tokenHash", LocalDelegationStore.tokenHash(mcpToken), "subject", subject, "resource",
                "ruoyi-api", "headers",
                Map.of("Authorization", "Bearer " + businessToken, "clientid", "trusted-client"), "expiresAt",
                expiry.toString());
    }

    static Path create() {
        try {
            Path file = Files.createTempFile("ruoyi-delegation-test-", ".json");
            new ObjectMapper().writeValue(file.toFile(), List.of(
                    entry(TOKEN, "alice", "sample-only-token", Instant.now().plusSeconds(600)),
                    entry("sample-mcp-bob-token", "bob", "bob-business-token", Instant.now().plusSeconds(600)),
                    entry("sample-mcp-denied-token", "denied", "denied-business-token", Instant.now().plusSeconds(600)),
                    entry("sample-mcp-expired-token", "expired", "sample-only-token", Instant.now().minusSeconds(1))));
            file.toFile().deleteOnExit();
            return file;
        }
        catch (Exception error) {
            throw new IllegalStateException(error);
        }
    }

}
