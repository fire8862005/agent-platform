package quick.start.boot.mdsassistant;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.oauth2.core.oidc.OidcUserInfo;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withNoContent;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class MdsSessionsTest {

    @Test
    void logoutRevokesOnlyTheCurrentBrowserBusinessSession() throws Exception {
        var builder = RestClient.builder().baseUrl("https://mds.test");
        var server = MockRestServiceServer.bindTo(builder).build();
        var resource = "https://mds.test/internal/maxkey/session";
        var ticket = "{\"access_token\":\"test-token\",\"refresh_token\":\"test-refresh\",\"expiration\":123}";
        var issued = new java.util.ArrayList<UUID>();
        var revoked = new java.util.ArrayList<UUID>();
        for (int count = 0; count < 3; count++) {
            server.expect(requestTo(resource))
                .andExpect(request -> issued.add(sessionId(request, "issue")))
                .andRespond(withSuccess(ticket, MediaType.APPLICATION_JSON));
        }
        server.expect(requestTo(resource))
            .andExpect(request -> revoked.add(sessionId(request, "revoke")))
            .andRespond(withNoContent());
        var user = mock(OidcUser.class);
        var issuer = java.net.URI.create("https://issuer.test").toURL();
        when(user.getIssuer()).thenReturn(issuer);
        when(user.getSubject()).thenReturn("subject");
        when(user.getUserInfo()).thenReturn(new OidcUserInfo(Map.of("userId", "actor")));
        var sessions = new MdsSessions(builder.build(),
                new MdsSessions.Settings("test-signing-key-at-least-32-bytes", Map.of("actor", "auditor"), Map.of()),
                issuer.toString());
        var first = new MockHttpSession();
        var second = new MockHttpSession();
        assertThat(sessions.issue(user, first).access_token()).isEqualTo("test-token");
        sessions.issue(user, first);
        sessions.issue(user, second);
        sessions.revoke(first);
        sessions.revoke(first);
        assertThat(issued.get(0)).isEqualTo(issued.get(1)).isNotEqualTo(issued.get(2));
        assertThat(revoked).containsExactly(issued.get(0));
        server.verify();
    }

    @Test
    void capabilityGrantsAreCheckedForTheMappedAccountBeforeIssuingAnySession() throws Exception {
        var builder = RestClient.builder().baseUrl("https://mds.test");
        var server = MockRestServiceServer.bindTo(builder).build();
        var issuer = java.net.URI.create("https://issuer.test").toURL();
        var user = mock(OidcUser.class);
        when(user.getIssuer()).thenReturn(issuer);
        when(user.getSubject()).thenReturn("subject");
        when(user.getUserInfo()).thenReturn(new OidcUserInfo(Map.of("userId", "actor")));
        var settings = new MdsSessions.Settings("test-signing-key-at-least-32-bytes", Map.of("actor", "auditor"),
                Map.of("auditor", java.util.List.of("equipment.master")));
        var sessions = new MdsSessions(builder.build(), settings, issuer.toString());
        sessions.authorizeQuery(user, "equipment.master");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> sessions.authorizeQuery(user, "flow.detail"))
            .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        var noGrants = new MdsSessions(builder.build(),
                new MdsSessions.Settings(settings.bridgeKey(), settings.accounts(), Map.of()), issuer.toString());
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> noGrants.authorizeQuery(user, "equipment.master"))
            .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        server.verify();
    }

    private UUID sessionId(org.springframework.http.client.ClientHttpRequest request, String operation) {
        var body = ((org.springframework.mock.http.client.MockClientHttpRequest) request)
            .getBodyAsString(StandardCharsets.UTF_8);
        var parts = JsonMapper.builder().build().readTree(body).path("claim").asString().split("\n");
        assertThat(parts).hasSize(6).startsWith("mds-session-v2", "auditor", operation);
        assertThat(request.getHeaders().getFirst("X-Mds-Assertion")).hasSize(43);
        return UUID.fromString(parts[4]);
    }

}
