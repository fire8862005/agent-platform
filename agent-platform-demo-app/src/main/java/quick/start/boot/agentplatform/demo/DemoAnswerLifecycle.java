package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.springai.AgentClient;
import quick.start.boot.agentplatform.springai.AgentExecutionLifecycle;
import quick.start.boot.agentplatform.springai.AgentRequestContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 每次执行独立创建；用日志演示业务回调，实际业务可在对应阶段管理任务记录和资源。 */
public final class DemoAnswerLifecycle implements AgentExecutionLifecycle<AgentClient.Answer> {

    private static final Logger log = LoggerFactory.getLogger(DemoAnswerLifecycle.class);

    private String executionId;

    @Override
    public void onStart(AgentRequestContext context) {
        executionId = context.executionId();
        log.info("demo.task.started executionId={}", executionId);
    }

    @Override
    public void onResult(AgentClient.Answer result) {
        log.info("demo.task.result executionId={} evidenceStatus={}", executionId, result.evidenceStatus());
    }

    @Override
    public void onComplete() {
        log.info("demo.task.completed executionId={}", executionId);
    }

    @Override
    public void onError(Throwable error) {
        log.info("demo.task.failed executionId={} errorType={}", executionId, error.getClass().getName());
    }

    @Override
    public void onCancel() {
        log.info("demo.task.cancelled executionId={}", executionId);
    }

    @Override
    public void close() {
        log.info("demo.task.closed executionId={}", executionId);
    }

}
