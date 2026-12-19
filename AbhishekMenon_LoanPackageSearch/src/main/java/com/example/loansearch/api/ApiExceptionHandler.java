package com.example.loansearch.api;

import com.example.loansearch.exception.InvalidRequestException;
import com.example.loansearch.exception.InvalidSearchQueryException;
import com.example.loansearch.exception.LoanSearchException;
import com.example.loansearch.exception.ManifestException;
import com.example.loansearch.exception.ResourceNotFoundException;
import com.example.loansearch.exception.SearchIndexException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import java.util.List;
import java.util.stream.Collectors;

/**
 * Translates every failure into an RFC 7807 {@link ProblemDetail}. Extending
 * {@link ResponseEntityExceptionHandler} keeps Spring MVC's own errors (404, 405, 400, ...) in the same format.
 */
@RestControllerAdvice
public class ApiExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    public record FieldViolation(String field, String message) {
    }

    @ExceptionHandler(LoanSearchException.class)
    public ProblemDetail handleDomainException(LoanSearchException exception) {
        return switch (exception) {
            case ResourceNotFoundException e -> problem(HttpStatus.NOT_FOUND, "Resource not found", e);
            case InvalidRequestException e -> problem(HttpStatus.BAD_REQUEST, "Invalid request", e);
            case InvalidSearchQueryException e -> problem(HttpStatus.BAD_REQUEST, "Invalid search query", e);
            case ManifestException e -> unavailable("Package manifest unavailable", e);
            case SearchIndexException e -> unavailable("Search index unavailable", e);
        };
    }

    /** Last resort: the cause is logged, but internals are never echoed to the client. */
    @ExceptionHandler(Exception.class)
    public ProblemDetail handleUnexpected(Exception exception) {
        log.error("Unexpected error", exception);
        var problem = ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, "An unexpected error occurred.");
        problem.setTitle("Internal server error");
        return problem;
    }

    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException exception,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        List<FieldViolation> violations = exception.getBindingResult().getFieldErrors().stream()
                .map(error -> new FieldViolation(error.getField(), error.getDefaultMessage()))
                .toList();
        var problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, describe(violations));
        problem.setTitle("Validation failed");
        problem.setProperty("errors", violations);
        return handleExceptionInternal(exception, problem, headers, HttpStatus.BAD_REQUEST, request);
    }

    private static String describe(List<FieldViolation> violations) {
        return violations.isEmpty()
                ? "Request validation failed"
                : violations.stream().map(FieldViolation::message).collect(Collectors.joining("; "));
    }

    private static ProblemDetail problem(HttpStatus status, String title, LoanSearchException exception) {
        var problem = ProblemDetail.forStatusAndDetail(status, exception.getMessage());
        problem.setTitle(title);
        return problem;
    }

    private static ProblemDetail unavailable(String title, LoanSearchException exception) {
        log.error(title, exception);
        return problem(HttpStatus.SERVICE_UNAVAILABLE, title, exception);
    }
}