package quick.start.boot.mdsassistant;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import jakarta.servlet.http.HttpSession;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.server.ResponseStatusException;
import quick.start.boot.agentplatform.identity.AgentIdentity;
import quick.start.boot.agentplatform.identity.AgentIdentityException;
import quick.start.boot.agentplatform.identity.oidc.OidcAgentIdentityResolver;
import quick.start.boot.agentplatform.identity.session.BusinessSessionIssuer;
import quick.start.boot.agentplatform.identity.session.OidcBusinessSessions;

@Service
@EnableConfigurationProperties(MdsSessions.Settings.class)
final class MdsSessions {

    private final RestClient mds;

    private final Settings settings;

    private final OidcAgentIdentityResolver identities;

    private final OidcBusinessSessions<Lease> sessions;

    MdsSessions(RestClient mds, Settings settings, @Value("${MAXKEY_ISSUER}") String issuer) {
        this.mds = mds;
        this.settings = settings;
        if (settings.bridgeKey().getBytes(StandardCharsets.UTF_8).length < 32) {
            throw new IllegalArgumentException("MDS bridge key must have at least 32 bytes");
        }
        this.identities = new OidcAgentIdentityResolver(URI.create(issuer), "userId");
        this.sessions = new OidcBusinessSessions<>("mds", identities, new BusinessSessionIssuer<>() {
            @Override
            public Lease create(AgentIdentity identity) {
                return new Lease(username(identity), UUID.randomUUID());
            }

            @Override
            public void revoke(AgentIdentity identity, Lease lease) {
                MdsSessions.this.exchange(lease, "revoke", Void.class);
            }
        });
    }

    String username(OidcUser user) {
        try {
            return username(identities.resolve(user));
        }
        catch (AgentIdentityException error) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Untrusted or incomplete identity", error);
        }
    }

    Ticket issue(OidcUser user, HttpSession session) {
        username(user);
        try {
            return issue(sessions.getOrCreate(user, session));
        }
        catch (AgentIdentityException error) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Untrusted or incomplete identity", error);
        }
    }

    List<String> queryCapabilities(OidcUser user) {
        return List.copyOf(settings.queryCapabilities().getOrDefault(username(user), List.of()));
    }

    void authorizeQuery(OidcUser user, String capability) {
        if (!queryCapabilities(user).contains(capability)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "MDS query capability is not granted");
        }
    }

    void revoke(HttpSession session) {
        sessions.revoke(session);
    }

    private String username(AgentIdentity identity) {
        var username = settings.accounts().get(identity.accountId());
        if (username == null || !username.matches("[a-zA-Z0-9_.@-]{1,64}")) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "No MDS account mapped to this identity");
        }
        return username;
    }

    private Ticket issue(Lease lease) {
        var ticket = exchange(lease, "issue", Ticket.class);
        if (ticket == null || ticket.access_token() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "MDS did not issue a session");
        }
        return ticket;
    }

    private <T> T exchange(Lease lease, String operation, Class<T> responseType) {
        var claim = "mds-session-v2\n" + lease.username() + "\n" + operation + "\n" + Instant.now().getEpochSecond()
                + "\n" + lease.id() + "\n" + UUID.randomUUID();
        try {
            return mds.post()
                .uri("/internal/maxkey/session")
                .header("X-Mds-Assertion", sign(claim))
                .body(Map.of("claim", claim))
                .retrieve()
                .body(responseType);
        }
        catch (RestClientResponseException error) {
            if (error.getStatusCode().value() == 403) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "MDS rejected this account");
            }
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "MDS session exchange failed", error);
        }
        catch (RestClientException error) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "MDS session exchange failed", error);
        }
    }

    private String sign(String claim) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(settings.bridgeKey().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(mac.doFinal(claim.getBytes(StandardCharsets.UTF_8)));
        }
        catch (java.security.GeneralSecurityException error) {
            throw new IllegalStateException("Unable to sign MDS session request", error);
        }
    }

    private record Lease(String username, UUID id) implements java.io.Serializable {
    }

    record Ticket(String access_token, String refresh_token, long expiration) {
    }

    @ConfigurationProperties("mds")
    record Settings(String bridgeKey, Map<String, String> accounts,
            Map<String, java.util.List<String>> queryCapabilities) {
        Settings {
            accounts = accounts == null ? Map.of() : Map.copyOf(accounts);
            queryCapabilities = queryCapabilities == null ? Map.of()
                    : queryCapabilities.entrySet()
                        .stream()
                        .collect(java.util.stream.Collectors.toUnmodifiableMap(Map.Entry::getKey,
                                entry -> java.util.List.copyOf(entry.getValue())));
        }
    }

}
