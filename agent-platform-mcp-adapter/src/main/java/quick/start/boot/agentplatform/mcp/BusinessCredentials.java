package quick.start.boot.agentplatform.mcp;

import io.modelcontextprotocol.common.McpTransportContext;
import java.time.Instant;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.http.HttpHeaders;
import org.springframework.util.Assert;

/** 服务端解析的短期业务凭据；不进入工具 Schema、模型消息或日志。 */
public final class BusinessCredentials {

    static final String CONTEXT_KEY = "mcp.business.credentials";

    private static final Set<String> FORBIDDEN = Set.of("host", "connection", "content-length", "transfer-encoding",
            "cookie", "set-cookie", "proxy-authorization", "forwarded", "x-forwarded-for", "x-forwarded-host");

    private final Map<String, String> headers;

    private final Instant expiresAt;

    public BusinessCredentials(Map<String, String> headers, Instant expiresAt, Set<String> allowedHeaders) {
        Assert.notEmpty(headers, "Business credential headers are required");
        if (expiresAt == null || !expiresAt.isAfter(Instant.now())) {
            throw new ExpiredCredentialsException();
        }
        var allowed = allowedHeaders.stream()
            .map(name -> name.toLowerCase(Locale.ROOT))
            .collect(java.util.stream.Collectors.toSet());
        var seen = new HashSet<String>();
        headers.forEach((name, value) -> {
            String lower = name.toLowerCase(Locale.ROOT);
            Assert.isTrue(name.matches("[A-Za-z0-9!#$%&'*+.^_`|~-]+") && allowed.contains(lower)
                    && !FORBIDDEN.contains(lower) && seen.add(lower), "Business credential header is not allowed");
            Assert.isTrue(value != null && !value.isBlank() && value.chars().noneMatch(c -> c < 32 || c == 127),
                    "Business credential header value is invalid");
        });
        this.headers = Map.copyOf(headers);
        this.expiresAt = expiresAt;
    }

    public Map<String, String> headers() {
        requireActive();
        return headers;
    }

    public void applyTo(HttpHeaders target) {
        requireActive();
        headers.forEach(target::set);
    }

    private void requireActive() {
        Assert.state(expiresAt.isAfter(Instant.now()), "Business credentials expired");
    }

    public static BusinessCredentials from(ToolContext context) {
        if (context != null && context.getContext().get("exchange") instanceof McpTransportContext transport
                && transport.get(CONTEXT_KEY) instanceof BusinessDelegation delegation) {
            return delegation.resolve();
        }
        throw new IllegalStateException("Authenticated business delegation is required");
    }

    @Override
    public String toString() {
        return "BusinessCredentials[REDACTED]";
    }

    static final class ExpiredCredentialsException extends IllegalArgumentException {

        ExpiredCredentialsException() {
            super("Business credentials expired");
        }

    }

}
