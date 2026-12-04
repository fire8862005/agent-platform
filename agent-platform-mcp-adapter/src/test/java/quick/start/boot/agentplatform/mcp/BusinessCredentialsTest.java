package quick.start.boot.agentplatform.mcp;

import java.time.Instant;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.http.HttpHeaders;
import static org.assertj.core.api.Assertions.*;

class BusinessCredentialsTest {

    @Test
    void credentialsAreImmutableRedactedAndOnlyReadFromTrustedTransport() {
        var headers = new java.util.HashMap<>(Map.of("Authorization", "Bearer secret"));
        var credentials = new BusinessCredentials(headers, Instant.now().plusSeconds(60), Set.of("authorization"));
        headers.clear();
        assertThat(credentials.headers()).containsEntry("Authorization", "Bearer secret");
        assertThat(credentials.toString()).doesNotContain("secret");
        assertThatThrownBy(() -> credentials.headers().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> BusinessCredentials.from(new ToolContext(Map.of("headers", headers))))
            .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void unapprovedHeadersExpiredCredentialsAndHeaderInjectionAreRejected() {
        assertThatThrownBy(() -> new BusinessCredentials(Map.of("Host", "evil"), Instant.now().plusSeconds(60),
                Set.of("authorization")))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new BusinessCredentials(Map.of("Authorization", "Bearer x\r\nHost: evil"),
                Instant.now().plusSeconds(60), Set.of("authorization")))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new BusinessCredentials(Map.of("Authorization", "Bearer x"),
                Instant.now().minusSeconds(1), Set.of("authorization")))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void expiredCredentialsAreRejectedByBothApplyToAndHeaders() throws Exception {
        Instant expiresAt = Instant.now().plusMillis(80);
        var credentials = new BusinessCredentials(Map.of("Authorization", "Bearer short-lived"), expiresAt,
                Set.of("authorization"));
        while (!Instant.now().isAfter(expiresAt)) {
            Thread.sleep(15);
        }
        assertThatThrownBy(() -> credentials.applyTo(new HttpHeaders())).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(credentials::headers).isInstanceOf(IllegalStateException.class);
    }

}
