package quick.start.boot.agentplatform.mcp.client;

import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import quick.start.boot.agentplatform.springai.AgentPreparationContext;

/** 只记录可信连接名与执行标识，不输出返回值、凭据、地址或原始异常。 */
final class McpPreparationLogging {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(McpPreparationLogging.class);

    private McpPreparationLogging() {
    }

    static <T> T run(String name, McpConnectionException.Stage stage, AgentPreparationContext context,
            Supplier<T> action) {
        long start = System.nanoTime();
        boolean succeeded = false;
        log.info("agent.mcp.stage.start executionId={} connection={} stage={}", context.executionId(), name, stage);
        try {
            context.ensureActive();
            T result = action.get();
            succeeded = true;
            return result;
        }
        catch (McpConnectionException error) {
            throw error;
        }
        catch (RuntimeException error) {
            throw new McpConnectionException(name, stage, error);
        }
        finally {
            long elapsed = System.nanoTime() - start;
            log.info("agent.mcp.stage.end executionId={} connection={} stage={} outcome={} durationMs={} durationNs={}",
                    context.executionId(), name, stage, succeeded ? "succeeded" : "failed",
                    TimeUnit.NANOSECONDS.toMillis(elapsed), elapsed);
        }
    }

}
