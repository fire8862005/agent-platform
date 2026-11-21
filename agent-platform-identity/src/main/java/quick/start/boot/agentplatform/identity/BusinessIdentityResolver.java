package quick.start.boot.agentplatform.identity;

@FunctionalInterface
public interface BusinessIdentityResolver<P> {

    AgentIdentity resolve(P principal);

}
