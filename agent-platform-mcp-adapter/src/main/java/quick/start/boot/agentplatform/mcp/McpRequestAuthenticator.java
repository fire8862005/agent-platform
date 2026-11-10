package quick.start.boot.agentplatform.mcp;

import jakarta.servlet.http.HttpServletRequest;
import java.util.function.Supplier;

/**
 * MCP 入口的可信认证桥接。实现必须完成认证和调用授权，返回绑定本次身份的延迟凭据解析函数。 必须拒绝未认证或未授权请求；不得返回 null。不得从模型参数或 _meta
 * 取身份； 返回函数应捕获可信身份快照，不得访问已结束的请求或依赖线程上下文。
 */
@FunctionalInterface
public interface McpRequestAuthenticator {

    Supplier<BusinessCredentials> authenticate(HttpServletRequest request);

}
