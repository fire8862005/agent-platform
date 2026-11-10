package quick.start.boot.agentplatform.web;

import quick.start.boot.agentplatform.springai.AgentStreamEvent;
import org.springframework.http.codec.ServerSentEvent;

/** 只定义业务对外事件与错误协议，订阅、心跳和资源清理由适配器负责。 */
public interface AgentSseEventMapper<T> {

    ServerSentEvent<T> map(AgentStreamEvent event);

    ServerSentEvent<T> mapError(Throwable error, String executionId);

}
