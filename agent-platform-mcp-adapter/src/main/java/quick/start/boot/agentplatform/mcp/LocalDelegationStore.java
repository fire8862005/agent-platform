package quick.start.boot.agentplatform.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.server.resource.introspection.BadOpaqueTokenException;
import org.springframework.security.oauth2.server.resource.introspection.OpaqueTokenIntrospector;
import org.springframework.util.Assert;

/** 仅供本机联调的可信文件委托；每次读取以便撤销，生产模式不装配。 */
public final class LocalDelegationStore implements OpaqueTokenIntrospector {

    private final Path file;

    private final ObjectMapper json;

    private final String resource;

    private final Set<String> allowedHeaders;

    public LocalDelegationStore(Path file, ObjectMapper json, String resource, Set<String> allowedHeaders) {
        Assert.isTrue(Files.isRegularFile(file), "Delegation file is required");
        this.file = file;
        this.json = json;
        this.resource = resource;
        this.allowedHeaders = Set.copyOf(allowedHeaders);
    }

    @Override
    public OAuth2AuthenticatedPrincipal introspect(String token) {
        try {
            JsonNode entries = json.readTree(file.toFile());
            Assert.isTrue(entries.isArray(), "Delegations must be an array");
            String hash = tokenHash(token);
            for (JsonNode entry : entries) {
                if (hash.equals(entry.path("tokenHash").asText())) {
                    return principal(entry);
                }
            }
        }
        catch (Exception error) {
            throw new BadOpaqueTokenException("Invalid or expired delegation");
        }
        throw new BadOpaqueTokenException("Invalid or expired delegation");
    }

    private OAuth2AuthenticatedPrincipal principal(JsonNode entry) {
        Assert.isTrue(resource.equals(entry.path("resource").asText()), "Delegation resource mismatch");
        String subject = entry.path("subject").asText();
        Assert.hasText(subject, "Delegation subject is required");
        var credentials = CredentialResponse.credentials(entry, allowedHeaders);
        return new DefaultOAuth2AuthenticatedPrincipal(subject, Map.of(BusinessCredentials.CONTEXT_KEY, credentials),
                List.of(new SimpleGrantedAuthority("SCOPE_mcp.invoke")));
    }

    public static String tokenHash(String token) {
        try {
            return HexFormat.of()
                .formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        }
        catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable");
        }
    }

}
