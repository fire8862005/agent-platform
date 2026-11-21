package quick.start.boot.agentplatform.identity.oidc;

import java.net.URI;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.core.oidc.OidcUserInfo;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import quick.start.boot.agentplatform.identity.AgentIdentity;
import quick.start.boot.agentplatform.identity.AgentIdentityException;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class OidcAgentIdentityResolverTest {

    private static final URI ISSUER = URI.create("https://identity.example.test");

    @Test
    void resolvesOnlyTheConfiguredTrustedIssuerAndAccountClaim() throws Exception {
        var user = oidcUser(ISSUER, "subject-1", Map.of("userId", "account-7"));

        var identity = new OidcAgentIdentityResolver(ISSUER, "userId").resolve(user);

        assertThat(identity).isEqualTo(new AgentIdentity(ISSUER, "subject-1", "account-7"));
    }

    @Test
    void rejectsAnUntrustedIssuer() throws Exception {
        var user = oidcUser(URI.create("https://other.example.test"), "subject-1", Map.of("userId", "account-7"));

        assertThatThrownBy(() -> new OidcAgentIdentityResolver(ISSUER, "userId").resolve(user))
            .isInstanceOf(AgentIdentityException.class);
    }

    @Test
    void rejectsAnIdentityWithoutTheConfiguredAccountClaim() throws Exception {
        var user = oidcUser(ISSUER, "subject-1", Map.of("preferred_username", "someone"));

        assertThatThrownBy(() -> new OidcAgentIdentityResolver(ISSUER, "userId").resolve(user))
            .isInstanceOf(AgentIdentityException.class);
    }

    private static OidcUser oidcUser(URI issuer, String subject, Map<String, Object> claims) throws Exception {
        var user = mock(OidcUser.class);
        when(user.getIssuer()).thenReturn(issuer.toURL());
        when(user.getSubject()).thenReturn(subject);
        when(user.getUserInfo()).thenReturn(new OidcUserInfo(claims));
        return user;
    }

}
