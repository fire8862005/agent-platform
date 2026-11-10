package quick.start.boot.agentplatform.mcp;

import org.springframework.security.core.Authentication;

/** 请求内的可信主体绑定；仅执行工具时解析业务凭据，发现工具不依赖凭据库。 */
record BusinessDelegation(Authentication authentication, BusinessCredentialResolver resolver) {
    BusinessCredentials resolve() {
        return resolver.resolve(authentication);
    }

    @Override
    public String toString() {
        return "BusinessDelegation[REDACTED]";
    }
}
