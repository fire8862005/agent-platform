package quick.start.boot.agentplatform.identity.session;

import java.net.URI;
import java.util.ArrayList;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import quick.start.boot.agentplatform.identity.AgentIdentity;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class OidcBusinessSessionsTest {

    private static final AgentIdentity FIRST = new AgentIdentity(URI.create("https://id.test"), "subject-1",
            "account-1");

    private static final AgentIdentity SECOND = new AgentIdentity(URI.create("https://id.test"), "subject-2",
            "account-2");

    private static final OidcUser USER_ONE = mock(OidcUser.class);

    private static final OidcUser USER_TWO = mock(OidcUser.class);

    @Test
    void isolatesBrowserSessionsAndRevokesOnIdentitySwitch() {
        var issued = new ArrayList<String>();
        var revoked = new ArrayList<String>();
        var manager = new OidcBusinessSessions<String>("mds", principal -> principal == USER_ONE ? FIRST : SECOND,
                new BusinessSessionIssuer<>() {
                    @Override
                    public String create(AgentIdentity identity) {
                        var value = identity.accountId() + ":" + UUID.randomUUID();
                        issued.add(value);
                        return value;
                    }

                    @Override
                    public void revoke(AgentIdentity identity, String lease) {
                        revoked.add(lease);
                    }
                });
        var firstBrowser = new MockHttpSession();
        var secondBrowser = new MockHttpSession();

        assertThat(manager.getOrCreate(USER_ONE, firstBrowser)).startsWith("account-1:");
        assertThat(manager.getOrCreate(USER_ONE, firstBrowser)).isEqualTo(issued.get(0));
        assertThat(manager.getOrCreate(USER_ONE, secondBrowser)).startsWith("account-1:").isNotEqualTo(issued.get(0));
        manager.getOrCreate(USER_TWO, firstBrowser);
        manager.revoke(firstBrowser);
        manager.revoke(firstBrowser);

        assertThat(revoked).hasSize(2);
        assertThat(revoked.get(0)).startsWith("account-1:");
        assertThat(revoked.get(1)).startsWith("account-2:");
        assertThat(manager.identity(firstBrowser)).isNull();
        assertThat(manager.identity(secondBrowser)).isEqualTo(FIRST);
    }

    @Test
    void clearsTheBrowserLeaseEvenWhenDownstreamRevocationFails() {
        var manager = new OidcBusinessSessions<String>("mds", principal -> FIRST, new BusinessSessionIssuer<>() {
            @Override
            public String create(AgentIdentity identity) {
                return "lease";
            }

            @Override
            public void revoke(AgentIdentity identity, String lease) {
                throw new IllegalStateException("downstream unavailable");
            }
        });
        var browser = new MockHttpSession();
        manager.getOrCreate(USER_ONE, browser);

        assertThatThrownBy(() -> manager.revoke(browser)).isInstanceOf(IllegalStateException.class);

        assertThat(manager.identity(browser)).isNull();
        assertThatCode(() -> manager.revoke(browser)).doesNotThrowAnyException();
    }

}
