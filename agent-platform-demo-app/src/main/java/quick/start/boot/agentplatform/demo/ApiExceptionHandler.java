package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.springai.AgentExecutionException;
import quick.start.boot.agentplatform.springai.AgentRequestValidationException;
import quick.start.boot.agentplatform.springai.AgentNotFoundException;
import java.io.IOException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.util.DisconnectedClientHelper;

@RestControllerAdvice
public class ApiExceptionHandler {

    @ExceptionHandler(AgentNotFoundException.class)
    public ProblemDetail agentNotFound() {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, "未找到可用的 Agent，请检查已注册的 Agent ID。");
    }

    @ExceptionHandler(AgentExecutionException.class)
    public ProblemDetail executionFailed(AgentExecutionException error) {
        var problem = ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, "Agent 执行失败，请通过执行 ID 查询日志。");
        problem.setProperty("executionId", error.executionId());
        problem.setProperty("evidence", error.evidence());
        return problem;
    }

    @ExceptionHandler(AgentRequestValidationException.class)
    public ProblemDetail invalidRequest(IllegalArgumentException error) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, error.getMessage());
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ProblemDetail invalidApplicationRequest() {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "请求参数不合法。");
    }

    @ExceptionHandler(IOException.class)
    public void streamDisconnected(IOException error) throws IOException {
        if (DisconnectedClientHelper.isClientDisconnectedException(error)
                || error instanceof AsyncRequestNotUsableException) {
            // 响应已经不可写，不能再尝试返回 JSON 错误或把主动停止视为 Agent 执行失败。
            return;
        }
        throw error;
    }

}
