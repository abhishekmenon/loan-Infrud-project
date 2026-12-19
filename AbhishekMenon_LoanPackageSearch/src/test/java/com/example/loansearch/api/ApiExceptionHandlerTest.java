package com.example.loansearch.api;

import com.example.loansearch.exception.InvalidRequestException;
import com.example.loansearch.exception.InvalidSearchQueryException;
import com.example.loansearch.exception.ManifestException;
import com.example.loansearch.exception.ResourceNotFoundException;
import com.example.loansearch.exception.SearchIndexException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.FieldError;
import org.springframework.validation.ObjectError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.context.request.ServletWebRequest;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Pure translation logic: each exception type maps to a fixed status, title and safe detail. */
class ApiExceptionHandlerTest {

    private ApiExceptionHandler handler;

    @BeforeEach
    void setUp() {
        handler = new ApiExceptionHandler();
    }

    @Test
    @DisplayName("domain: ResourceNotFoundException becomes 404 'Resource not found' with the exception message")
    void resourceNotFound() {
        // When
        ProblemDetail problem = handler.handleDomainException(new ResourceNotFoundException("The original PDF is not available"));

        // Then
        assertThat(problem.getStatus()).isEqualTo(404);
        assertThat(problem.getTitle()).isEqualTo("Resource not found");
        assertThat(problem.getDetail()).isEqualTo("The original PDF is not available");
    }

    @Test
    @DisplayName("domain: InvalidRequestException becomes 400 'Invalid request'")
    void invalidRequest() {
        // When
        ProblemDetail problem = handler.handleDomainException(new InvalidRequestException("page must be >= 1"));

        // Then
        assertThat(problem.getStatus()).isEqualTo(400);
        assertThat(problem.getTitle()).isEqualTo("Invalid request");
        assertThat(problem.getDetail()).isEqualTo("page must be >= 1");
    }

    @Test
    @DisplayName("domain: InvalidSearchQueryException becomes 400 'Invalid search query'")
    void invalidSearchQuery() {
        // When
        ProblemDetail problem = handler.handleDomainException(new InvalidSearchQueryException("Invalid search query: bad"));

        // Then
        assertThat(problem.getStatus()).isEqualTo(400);
        assertThat(problem.getTitle()).isEqualTo("Invalid search query");
        assertThat(problem.getDetail()).isEqualTo("Invalid search query: bad");
    }

    @Test
    @DisplayName("domain: ManifestException becomes 503 'Package manifest unavailable'")
    void manifestUnavailable() {
        // When
        ProblemDetail problem = handler.handleDomainException(new ManifestException("Overlapping document page ranges at b"));

        // Then
        assertThat(problem.getStatus()).isEqualTo(503);
        assertThat(problem.getTitle()).isEqualTo("Package manifest unavailable");
        assertThat(problem.getDetail()).isEqualTo("Overlapping document page ranges at b");
    }

    @Test
    @DisplayName("domain: SearchIndexException becomes 503 'Search index unavailable'")
    void searchIndexUnavailable() {
        // When
        ProblemDetail problem = handler.handleDomainException(new SearchIndexException("Index build failed", new IOException("disk")));

        // Then
        assertThat(problem.getStatus()).isEqualTo(503);
        assertThat(problem.getTitle()).isEqualTo("Search index unavailable");
        assertThat(problem.getDetail()).isEqualTo("Index build failed");
    }

    @Test
    @DisplayName("unexpected: any other exception becomes a generic 500 that does not echo the internal message")
    void unexpectedException() {
        // When
        ProblemDetail problem = handler.handleUnexpected(
                new UncheckedIOException("Unable to read OCR file secret-path.txt", new IOException("denied")));

        // Then
        assertThat(problem.getStatus()).isEqualTo(500);
        assertThat(problem.getTitle()).isEqualTo("Internal server error");
        assertThat(problem.getDetail()).isEqualTo("An unexpected error occurred.").doesNotContain("secret-path");
    }

    // ---------------------------------------------------------------- bean validation

    private static MethodArgumentNotValidException invalidArgument(BeanPropertyBindingResult bindingResult) throws Exception {
        MethodParameter parameter = new MethodParameter(Object.class.getDeclaredMethod("equals", Object.class), 0);
        return new MethodArgumentNotValidException(parameter, bindingResult);
    }

    private ResponseEntity<Object> handle(MethodArgumentNotValidException exception) {
        return handler.handleMethodArgumentNotValid(exception, new HttpHeaders(), HttpStatus.BAD_REQUEST,
                new ServletWebRequest(new MockHttpServletRequest()));
    }

    @Test
    @DisplayName("validation: lists every violated field and joins their messages into the detail")
    void validationFailureListsFieldErrors() throws Exception {
        // Given
        var errors = new BeanPropertyBindingResult(new Object(), "searchRequest");
        errors.addError(new FieldError("searchRequest", "q", "q is required"));
        errors.addError(new FieldError("searchRequest", "size", "size must be between 1 and 100"));

        // When
        ResponseEntity<Object> response = handle(invalidArgument(errors));

        // Then
        assertThat(response.getStatusCode().value()).isEqualTo(400);
        ProblemDetail problem = (ProblemDetail) response.getBody();
        assertThat(problem).isNotNull();
        assertThat(problem.getTitle()).isEqualTo("Validation failed");
        assertThat(problem.getDetail()).isEqualTo("q is required; size must be between 1 and 100");
        assertThat(problem.getProperties()).containsKey("errors");
        assertThat(problem.getProperties().get("errors")).asList().containsExactly(
                new ApiExceptionHandler.FieldViolation("q", "q is required"),
                new ApiExceptionHandler.FieldViolation("size", "size must be between 1 and 100"));
    }

    @Test
    @DisplayName("validation: falls back to a generic detail when there are no field-level errors")
    void validationFailureWithoutFieldErrors() throws Exception {
        // Given
        var errors = new BeanPropertyBindingResult(new Object(), "searchRequest");
        errors.addError(new ObjectError("searchRequest", "object level problem"));

        // When
        ProblemDetail problem =(ProblemDetail) handle(invalidArgument(errors)).getBody();

        // Then
        assertThat(problem).isNotNull();
        assertThat(problem.getDetail()).isEqualTo("Request validation failed");
        assertThat((List<?>) problem.getProperties().get("errors")).isEmpty();
    }
}