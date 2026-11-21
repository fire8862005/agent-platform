package quick.start.boot.agentplatform.identity.oidc;

import java.net.URI;
import java.util.Map;
import java.util.Objects;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import quick.start.boot.agentplatform.identity.AgentIdentity;
import quick.start.boot.agentplatform.identity.AgentIdentityException;
import quick.start.boot.agentplatform.identity.BusinessIdentityResolver;

/** Resolves only an OIDC principal issued by the configured provider. */
public final class OidcAgentIdentityResolver implements BusinessIdentityResolver<OidcUser> {

    private final URI trustedIssuer;

    private final String accountClaim;

    public OidcAgentIdentityResolver(URI trustedIssuer, String accountClaim) {
        this.trustedIssuer = Objects.requireNonNull(trustedIssuer, "trustedIssuer");
        if (!trustedIssuer.isAbsolute()) {
            throw new IllegalArgumentException("trustedIssuer must be absolute");
        }
        if (accountClaim == null || accountClaim.isBlank()) {
            throw new IllegalArgumentException("accountClaim must not be blank");
        }
        this.accountClaim = accountClaim;
    }

    @Override
    public AgentIdentity resolve(OidcUser user) {
        if (user == null || user.getIssuer() == null) {
            throw new AgentIdentityException("OIDC principal is missing an issuer");
        }
        URI issuer;
        try {
            issuer = user.getIssuer().toURI();
        }
        catch (Exception error) {
            throw new AgentIdentityException("OIDC issuer is invalid");
        }
        if (!trustedIssuer.equals(issuer)) {
            throw new AgentIdentityException("OIDC issuer is not trusted");
        }
        var subject = user.getSubject();
        var accountId = claim(user);
        if (subject == null || subject.isBlank() || accountId == null || accountId.isBlank()) {
            throw new AgentIdentityException("OIDC principal is missing the business identity claim");
        }
        return new AgentIdentity(issuer, subject, accountId);
    }

    private String claim(OidcUser user) {
        if (user.getUserInfo() != null) {
            var value = user.getUserInfo().getClaimAsString(accountClaim);
            if (value != null) {
                return value;
            }
        }
        Map<String, Object> claims = user.getAttributes();
        if (claims == null) {
            return null;
        }
        var value = claims.get(accountClaim);
        return value == null ? null : value.toString();
    }

}
