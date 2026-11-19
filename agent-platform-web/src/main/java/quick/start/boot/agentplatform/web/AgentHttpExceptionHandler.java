package quick.start.boot.agentplatform.web;

import quick.start.boot.agentplatform.springai.AgentExecutionException;
import quick.start.boot.agentplatform.springai.AgentNotFoundException;
import quick.start.boot.agentplatform.springai.AgentRequestValidationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;

/**
 * Extend in the application's RestControllerAdvice to opt in to the default HTTP error
 * contract.
 */
public abstract class AgentHttpExceptionHandler {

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

    protected static ProblemDetail problem(HttpStatus status, AgentPublicError error) {
        var problem = ProblemDetail.forStatusAndDetail(status, error.notice());
        problem.setProperty("code", error.code());
        problem.setProperty("notice", error.notice());
        problem.setProperty("executionId", error.executionId());
        return problem;
    }

}
