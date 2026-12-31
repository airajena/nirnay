package io.github.airajena.nirnay.payouts.api;

import io.github.airajena.nirnay.payouts.InsufficientBalanceException;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.transaction.TransactionException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import tools.jackson.core.JacksonException;

/** Turns every exception into {@code application/problem+json} with a stable code. */
@RestControllerAdvice
final class ErrorHandler {

    private static final Logger LOG = LoggerFactory.getLogger(ErrorHandler.class);

    @ExceptionHandler
    ResponseEntity<ProblemDetail> refused(ApiException e) {
        return problem(e.code(), e.code().status(), e.detail());
    }

    @ExceptionHandler
    ResponseEntity<ProblemDetail> insufficientBalance(InsufficientBalanceException e) {
        return problem(
                ErrorCode.INSUFFICIENT_BALANCE,
                ErrorCode.INSUFFICIENT_BALANCE.status(),
                "The amount is larger than the available balance.");
    }

    @ExceptionHandler
    ResponseEntity<ProblemDetail> unreadableBody(HttpMessageNotReadableException e) {
        // The original message names the field. The rest would repeat parts of the body.
        String detail = e.getCause() instanceof JacksonException json
                ? "The body is not valid: " + json.getOriginalMessage()
                : "A JSON body is required.";
        return problem(ErrorCode.INVALID_REQUEST, ErrorCode.INVALID_REQUEST.status(), detail);
    }

    /** An ID that is not a UUID cannot belong to anything. */
    @ExceptionHandler
    ResponseEntity<ProblemDetail> wrongType(MethodArgumentTypeMismatchException e) {
        if (UUID.class.equals(e.getRequiredType())) {
            return problem(ErrorCode.NOT_FOUND, ErrorCode.NOT_FOUND.status(), "There is no such object.");
        }
        return problem(
                ErrorCode.INVALID_REQUEST, ErrorCode.INVALID_REQUEST.status(), "'" + e.getName() + "' is not valid.");
    }

    @ExceptionHandler({
        DataAccessResourceFailureException.class,
        TransientDataAccessException.class,
        RecoverableDataAccessException.class,
        TransactionException.class
    })
    ResponseEntity<ProblemDetail> databaseUnreachable(Exception e) {
        LOG.warn("database unavailable: {}", e.toString());
        return problem(
                ErrorCode.UNAVAILABLE,
                ErrorCode.UNAVAILABLE.status(),
                "The service is not available at the moment. It is safe to repeat the request with the same key.");
    }

    @ExceptionHandler
    ResponseEntity<ProblemDetail> anythingElse(Exception e) {
        if (e instanceof ErrorResponse known && known.getStatusCode().is4xxClientError()) {
            HttpStatusCode status = known.getStatusCode();
            ErrorCode code = status.value() == 404 ? ErrorCode.NOT_FOUND : ErrorCode.INVALID_REQUEST;
            String detail = known.getBody().getDetail();
            return problem(code, status, detail == null ? "The request is not valid." : detail);
        }
        LOG.error("unexpected error", e);
        return problem(ErrorCode.INTERNAL, ErrorCode.INTERNAL.status(), "Something went wrong on our side.");
    }

    private static ResponseEntity<ProblemDetail> problem(ErrorCode code, HttpStatusCode status, String detail) {
        return ResponseEntity.status(status).body(body(code, status, detail));
    }

    static ProblemDetail body(ErrorCode code, HttpStatusCode status, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setProperty("code", code.name());
        return problem;
    }
}
