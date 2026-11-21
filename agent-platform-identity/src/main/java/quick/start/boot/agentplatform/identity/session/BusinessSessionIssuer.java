package quick.start.boot.agentplatform.identity.session;

import java.io.Serializable;
import quick.start.boot.agentplatform.identity.AgentIdentity;

/** Creates and revokes one downstream business-session lease. */
public interface BusinessSessionIssuer<T extends Serializable> {

    T create(AgentIdentity identity);

    void revoke(AgentIdentity identity, T lease);

}
