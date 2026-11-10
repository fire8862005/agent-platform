package quick.start.boot.agentplatform.mcp;

import org.springframework.security.core.Authentication;

/** Spring Security 默认认证路径的凭据扩展；其他认证框架使用 McpRequestAuthenticator。 */
@FunctionalInterface
public interface BusinessCredentialResolver {

    BusinessCredentials resolve(Authentication authentication);

}
