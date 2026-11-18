package quick.start.boot.agentplatform.web;

import java.security.Principal;
import quick.start.boot.agentplatform.state.TaskKey;

/** Resolves tenant, subject and task identity at the HTTP boundary. */
@FunctionalInterface
public interface TaskOwnerResolver {

    TaskKey resolve(Principal principal);

}
