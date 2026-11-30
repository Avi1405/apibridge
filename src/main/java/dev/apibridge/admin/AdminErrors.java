package dev.apibridge.admin;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice(assignableTypes = AdminController.class)
class AdminErrors {
    private static final Logger LOG = LoggerFactory.getLogger(AdminErrors.class);

    @ExceptionHandler(ApiProblem.class)
    ProblemDetail applicationProblem(ApiProblem problem) {
        return problem.body();
    }

    @ExceptionHandler(Exception.class)
    ProblemDetail internalError(Exception error) {
        LOG.error("Management request failed ({})", error.getClass().getSimpleName());
        return new ApiProblem(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR",
                "The management request could not be completed.").body();
    }
}
