package quick.start.boot.agentplatform.identity.session;

import java.io.Serializable;
import java.util.Objects;
import jakarta.servlet.http.HttpSession;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.util.WebUtils;
import quick.start.boot.agentplatform.identity.AgentIdentity;
import quick.start.boot.agentplatform.identity.BusinessIdentityResolver;

/**
 * Keeps downstream business-session leases isolated by browser session and OIDC identity.
 */
public final class OidcBusinessSessions<T extends Serializable> {

    private final String attributeName;

    private final BusinessIdentityResolver<OidcUser> resolver;

    private final BusinessSessionIssuer<T> issuer;

    public OidcBusinessSessions(String name, BusinessIdentityResolver<OidcUser> resolver,
            BusinessSessionIssuer<T> issuer) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("name must not be blank");
        }
        this.attributeName = OidcBusinessSessions.class.getName() + "." + name;
        this.resolver = Objects.requireNonNull(resolver, "resolver");
        this.issuer = Objects.requireNonNull(issuer, "issuer");
    }

    public T getOrCreate(OidcUser principal, HttpSession session) {
        Objects.requireNonNull(session, "session");
        var identity = resolver.resolve(principal);
        synchronized (WebUtils.getSessionMutex(session)) {
            var binding = binding(session);
            if (binding != null && !binding.identity().equals(identity)) {
                session.removeAttribute(attributeName);
                issuer.revoke(binding.identity(), binding.lease());
                binding = null;
            }
            if (binding == null) {
                var lease = Objects.requireNonNull(issuer.create(identity), "issuer returned a null lease");
                binding = new Binding<>(identity, lease);
                session.setAttribute(attributeName, binding);
            }
            return binding.lease();
        }
    }

    public void revoke(HttpSession session) {
        Objects.requireNonNull(session, "session");
        synchronized (WebUtils.getSessionMutex(session)) {
            var binding = binding(session);
            if (binding == null) {
                return;
            }
            session.removeAttribute(attributeName);
            issuer.revoke(binding.identity(), binding.lease());
        }
    }

    public AgentIdentity identity(HttpSession session) {
        Objects.requireNonNull(session, "session");
        synchronized (WebUtils.getSessionMutex(session)) {
            var binding = binding(session);
            return binding == null ? null : binding.identity();
        }
    }

    private Binding<T> binding(HttpSession session) {
        var value = session.getAttribute(attributeName);
        if (value instanceof Binding<?> current) {
            @SuppressWarnings("unchecked")
            var typed = (Binding<T>) current;
            return typed;
        }
        return null;
    }

    private record Binding<T extends Serializable>(AgentIdentity identity, T lease) implements Serializable {
    }

}
