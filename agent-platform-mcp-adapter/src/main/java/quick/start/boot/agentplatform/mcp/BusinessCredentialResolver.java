package quick.start.boot.agentplatform.mcp;

import org.springframework.security.core.Authentication;

/** 只接收服务端认证结果；实现可接凭据库、OAuth token exchange 或企业授权服务。 */
@FunctionalInterface
public interface BusinessCredentialResolver {

    BusinessCredentials resolve(Authentication authentication);

}
