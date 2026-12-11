package quick.start.boot.agentplatform.state;

import java.time.Instant;
import java.util.Objects;

/** 运行所有权；token 仅供可信服务端保存和写回校验，不进入模型或客户端事件。 */
public record TaskRunLease(String owner, String token, Instant expiresAt) {
    public TaskRunLease {
        if (owner == null || owner.isBlank() || owner.length() > 128)
            throw new IllegalArgumentException("lease owner must contain 1..128 characters");
        if (token == null || token.isBlank() || token.length() > 128)
            throw new IllegalArgumentException("lease token must contain 1..128 characters");
        Objects.requireNonNull(expiresAt, "expiresAt");
    }
}
