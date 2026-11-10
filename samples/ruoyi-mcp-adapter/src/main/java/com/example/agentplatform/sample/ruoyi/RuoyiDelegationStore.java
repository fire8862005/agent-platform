package com.example.agentplatform.sample.ruoyi;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.server.resource.introspection.BadOpaqueTokenException;
import org.springframework.security.oauth2.server.resource.introspection.OpaqueTokenIntrospector;

/** 本机 sample 的受信任委托存储；生产部署替换为 IdP 校验和服务端凭据库。 */
public final class RuoyiDelegationStore implements OpaqueTokenIntrospector {

    private final Path file;

    private final ObjectMapper json;

    public RuoyiDelegationStore(Path file, ObjectMapper json) {
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException("Delegation file is required");
        }
        this.file = file;
        this.json = json;
    }

    @Override
    public OAuth2AuthenticatedPrincipal introspect(String token) {
        try {
            JsonNode entries = json.readTree(file.toFile());
            String hash = tokenHash(token);
            for (JsonNode entry : entries) {
                if (hash.equals(entry.path("tokenHash").asText())) {
                    return principal(entry);
                }
            }
        }
        catch (Exception error) {
            // 文件读取、解析和到期均拒绝；不把凭据内容放入异常或原始 cause。
            throw new BadOpaqueTokenException("Invalid or expired delegation");
        }
        throw new BadOpaqueTokenException("Invalid or expired delegation");
    }

    private OAuth2AuthenticatedPrincipal principal(JsonNode entry) {
        if (!Instant.parse(entry.path("expiresAt").asText()).isAfter(Instant.now())) {
            throw new BadOpaqueTokenException("Delegation expired");
        }
        String subject = entry.path("subject").asText();
        if (subject.isBlank()) {
            throw new BadOpaqueTokenException("Delegation subject is required");
        }
        var credentials = new RuoyiCredentials(entry.path("authorization").asText(), entry.path("clientId").asText());
        return new DefaultOAuth2AuthenticatedPrincipal(subject, Map.of(RuoyiCredentials.CONTEXT_KEY, credentials),
                List.of(new SimpleGrantedAuthority("SCOPE_ruoyi.read")));
    }

    static String tokenHash(String token) {
        try {
            return HexFormat.of()
                .formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        }
        catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable");
        }
    }

}
