package quick.start.boot.agentplatform.identity;

import java.io.Serializable;
import java.net.URI;
import java.util.Objects;

/** A trusted identity resolved at the business boundary. */
public record AgentIdentity(URI issuer, String subject, String accountId) implements Serializable {

    public AgentIdentity {
        Objects.requireNonNull(issuer, "issuer");
        if (!issuer.isAbsolute()) {
            throw new IllegalArgumentException("issuer must be absolute");
        }
        component(subject, "subject");
        component(accountId, "accountId");
    }

    private static void component(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }

}
