package quick.start.boot.agentplatform.demo;

import quick.start.boot.agentplatform.web.AgentHttpExceptionHandler;
import quick.start.boot.agentplatform.web.AgentPublicError;
import java.io.IOException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.util.DisconnectedClientHelper;

@RestControllerAdvice
public class ApiExceptionHandler extends AgentHttpExceptionHandler {

    @ExceptionHandler(IllegalArgumentException.class)
    public ProblemDetail invalidApplicationRequest() {
        return problem(HttpStatus.BAD_REQUEST, AgentPublicError.invalidRequest(null));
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
