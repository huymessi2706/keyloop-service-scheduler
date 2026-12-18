package com.keyloop.scheduler.exception;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.TypeMismatchException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.lang.Nullable;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.validation.method.ParameterErrors;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import com.keyloop.scheduler.dto.response.ApiError;
import com.keyloop.scheduler.dto.response.ApiResponse;
import com.keyloop.scheduler.dto.response.FieldIssue;

/**
 * The single place where exceptions become HTTP responses, always as an {@link ApiResponse} with
 * {@code success = false}. Controllers never catch. See docs/01-system-design.md section 5b.
 *
 * <p>Extending {@link ResponseEntityExceptionHandler} gives correct handling of the standard Spring MVC
 * exceptions (status codes, the {@code Allow} header on 405, ...). Its output is a {@code ProblemDetail}; we
 * intercept {@link #handleExceptionInternal} and re-express it in our envelope, so standard and business errors
 * look identical to a client.
 */
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    /** Our own business exceptions. */
    @ExceptionHandler(SchedulerException.class)
    ResponseEntity<Object> handleScheduler(SchedulerException ex, WebRequest request) {
        ErrorCode code = ex.getErrorCode();
        return respond(ex, code, code.status(), code.title(), ex.getMessage(), List.of(), new HttpHeaders(), request);
    }

    /** Database or connection pool unavailable: tell the client to retry shortly (see D10 on pool exhaustion). */
    @ExceptionHandler({DataAccessResourceFailureException.class, CannotCreateTransactionException.class})
    ResponseEntity<Object> handleUnavailable(Exception ex, WebRequest request) {
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.RETRY_AFTER, "5");
        ErrorCode code = ErrorCode.SERVICE_UNAVAILABLE;
        return respond(ex, code, code.status(), code.title(),
                "The service is temporarily unable to process requests. Please retry shortly.", List.of(), headers,
                request);
    }

    /** Last line of defence: never leak internals. */
    @ExceptionHandler(Exception.class)
    ResponseEntity<Object> handleAny(Exception ex, WebRequest request) {
        ErrorCode code = ErrorCode.INTERNAL_ERROR;
        return respond(ex, code, code.status(), code.title(),
                "An unexpected error occurred. Quote the correlationId when reporting it.", List.of(),
                new HttpHeaders(), request);
    }

    /** Standard Spring MVC exceptions (bad input, unknown URL, wrong method, ...) all pass through here. */
    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception ex, @Nullable Object body, HttpHeaders headers,
                                                             HttpStatusCode status, WebRequest request) {
        ErrorCode code = codeFor(ex, status);
        List<FieldIssue> issues = issuesFor(ex);
        String detail = !issues.isEmpty() ? summarise(issues)
                : body instanceof ProblemDetail problem && problem.getDetail() != null ? problem.getDetail()
                : String.valueOf(ex.getMessage());
        String title = code == ErrorCode.HTTP_ERROR ? reasonPhrase(status) : code.title();
        return respond(ex, code, status, title, detail, issues, headers, request);
    }

    private ResponseEntity<Object> respond(Exception ex, ErrorCode code, HttpStatusCode status, String title,
                                           String detail, List<FieldIssue> issues, HttpHeaders headers,
                                           WebRequest request) {
        String path = request instanceof ServletWebRequest servlet ? servlet.getRequest().getRequestURI() : null;
        ApiError error = new ApiError(code.name(), title, detail, path, issues.isEmpty() ? null : issues);

        // 4xx are the caller's mistakes: one line, no stack trace. 5xx are ours: full stack trace.
        if (status.is5xxServerError()) {
            log.error("Request failed with {}", status, ex);
        } else {
            log.info("Request rejected with {}: {}", status, ex.getMessage());
        }
        return ResponseEntity.status(status).headers(headers).body(ApiResponse.failure(error));
    }

    private static ErrorCode codeFor(Exception ex, HttpStatusCode status) {
        if (ex instanceof MethodArgumentNotValidException invalid) {
            // the same exception type is raised for a JSON body and for query parameters bound to a DTO
            boolean body = invalid.getParameter().hasParameterAnnotation(RequestBody.class);
            return body ? ErrorCode.VALIDATION_FAILED : ErrorCode.INVALID_PARAMETER;
        }
        if (ex instanceof HandlerMethodValidationException invalid) {
            // raised instead of MethodArgumentNotValidException when the method also has constraints on a header,
            // path variable or request parameter; a problem in the JSON body is still a VALIDATION_FAILED
            boolean body = invalid.getParameterValidationResults().stream()
                    .anyMatch(r -> r.getMethodParameter().hasParameterAnnotation(RequestBody.class));
            return body ? ErrorCode.VALIDATION_FAILED : ErrorCode.INVALID_PARAMETER;
        }
        if (ex instanceof TypeMismatchException || ex instanceof MissingServletRequestParameterException) {
            return ErrorCode.INVALID_PARAMETER;
        }
        if (ex instanceof MissingRequestHeaderException) {
            return ErrorCode.MISSING_HEADER;
        }
        if (ex instanceof HttpMessageNotReadableException) {
            return ErrorCode.MALFORMED_REQUEST;
        }
        if (status.is5xxServerError()) {
            return ErrorCode.INTERNAL_ERROR;
        }
        return ErrorCode.HTTP_ERROR;
    }

    /** Field-level detail for input problems: which input was wrong and why. */
    private static List<FieldIssue> issuesFor(Exception ex) {
        List<FieldIssue> issues = new ArrayList<>();
        if (ex instanceof MethodArgumentNotValidException invalid) {
            invalid.getBindingResult().getFieldErrors().forEach(e -> issues.add(new FieldIssue(e.getField(),
                    e.isBindingFailure() ? "has an invalid format" : String.valueOf(e.getDefaultMessage()))));
        } else if (ex instanceof HandlerMethodValidationException invalid) {
            invalid.getParameterValidationResults().forEach(result -> {
                if (result instanceof ParameterErrors errors) {          // an object (the JSON body): name the field
                    errors.getFieldErrors().forEach(e -> issues.add(new FieldIssue(e.getField(),
                            String.valueOf(e.getDefaultMessage()))));
                } else {                                                 // a single value (header, path, parameter)
                    String name = String.valueOf(result.getMethodParameter().getParameterName());
                    result.getResolvableErrors().forEach(e -> issues.add(new FieldIssue(name,
                            String.valueOf(e.getDefaultMessage()))));
                }
            });
        } else if (ex instanceof MethodArgumentTypeMismatchException mismatch) {
            issues.add(new FieldIssue(mismatch.getName(), "has an invalid format"));
        } else if (ex instanceof MissingServletRequestParameterException missing) {
            issues.add(new FieldIssue(missing.getParameterName(), "is required"));
        }
        return issues;
    }

    private static String summarise(List<FieldIssue> issues) {
        return "Invalid input: " + issues.stream().map(i -> i.field() + " " + i.message())
                .collect(Collectors.joining("; "));
    }

    private static String reasonPhrase(HttpStatusCode status) {
        HttpStatus known = HttpStatus.resolve(status.value());
        return known != null ? known.getReasonPhrase() : "HTTP error";
    }
}
