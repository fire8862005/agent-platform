package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.springai.AgentExecutionException;
import quick.start.boot.agentplatform.springai.AgentRequestValidationException;
import quick.start.boot.agentplatform.springai.AgentNotFoundException;
import quick.start.boot.agentplatform.web.AgentPublicError;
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
    public ProblemDetail agentNotFound(AgentNotFoundException error) {
        return problem(HttpStatus.NOT_FOUND, AgentPublicError.from(error, null));
    }

    @ExceptionHandler(AgentExecutionException.class)
    public ProblemDetail executionFailed(AgentExecutionException error) {
        return problem(HttpStatus.INTERNAL_SERVER_ERROR, AgentPublicError.from(error, null));
    }

    @ExceptionHandler(AgentRequestValidationException.class)
    public ProblemDetail invalidRequest(AgentRequestValidationException error) {
        return problem(HttpStatus.BAD_REQUEST, AgentPublicError.from(error, null));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ProblemDetail invalidApplicationRequest() {
        return problem(HttpStatus.BAD_REQUEST, AgentPublicError.invalidRequest(null));
    }

    private static ProblemDetail problem(HttpStatus status, AgentPublicError error) {
        var problem = ProblemDetail.forStatusAndDetail(status, error.notice());
        problem.setProperty("code", error.code());
        problem.setProperty("notice", error.notice());
        problem.setProperty("executionId", error.executionId());
        return problem;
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
