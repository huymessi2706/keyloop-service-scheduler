package com.keyloop.scheduler.common.error;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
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
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import com.keyloop.scheduler.common.web.CorrelationIdFilter;

/**
 * The single place where exceptions become HTTP responses (RFC 7807 problem details). Controllers never catch.
 * See docs/01-system-design.md section 5b for the mapping table.
 *
 * <p>Extending {@link ResponseEntityExceptionHandler} gives correct handling of the standard Spring MVC
 * exceptions; {@link #handleExceptionInternal} is overridden so that <em>every</em> response, standard or ours,
 * carries the same extension members ({@code code}, {@code correlationId}, {@code timestamp}).
 */
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    /** Our own business exceptions. */
    @ExceptionHandler(SchedulerException.class)
    ResponseEntity<Object> handleScheduler(SchedulerException ex, WebRequest request) {
        ErrorCode code = ex.getErrorCode();
        ProblemDetail body = ProblemDetail.forStatusAndDetail(code.status(), ex.getMessage());
        return handleExceptionInternal(ex, body, new HttpHeaders(), code.status(), request);
    }

    /** Database or connection pool unavailable: tell the client to retry shortly (see D10 on pool exhaustion). */
    @ExceptionHandler({DataAccessResourceFailureException.class, CannotCreateTransactionException.class})
    ResponseEntity<Object> handleUnavailable(Exception ex, WebRequest request) {
        ProblemDetail body = ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE,
                "The service is temporarily unable to process requests. Please retry shortly.");
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.RETRY_AFTER, "5");
        return handleExceptionInternal(ex, body, headers, HttpStatus.SERVICE_UNAVAILABLE, request);
    }

    /** Last line of defence: never leak internals. */
    @ExceptionHandler(Exception.class)
    ResponseEntity<Object> handleAny(Exception ex, WebRequest request) {
        ProblemDetail body = ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR,
                "An unexpected error occurred. Quote the correlationId when reporting it.");
        return handleExceptionInternal(ex, body, new HttpHeaders(), HttpStatus.INTERNAL_SERVER_ERROR, request);
    }

    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception ex, @Nullable Object body, HttpHeaders headers,
                                                             HttpStatusCode statusCode, WebRequest request) {
        ResponseEntity<Object> response = super.handleExceptionInternal(ex, body, headers, statusCode, request);
        if (response != null && response.getBody() instanceof ProblemDetail problem) {
            ErrorCode code = codeFor(ex, statusCode);
            problem.setType(code.type());
            if (!(ex instanceof SchedulerException)) {
                problem.setTitle(statusCode.is5xxServerError() ? code.title() : problem.getTitle());
            } else {
                problem.setTitle(code.title());
            }
            problem.setProperty("code", code.name());
            problem.setProperty("correlationId", MDC.get(CorrelationIdFilter.MDC_KEY));
            problem.setProperty("timestamp", Instant.now());
            if (request instanceof ServletWebRequest servletRequest) {
                problem.setInstance(java.net.URI.create(servletRequest.getRequest().getRequestURI()));
            }
            List<Map<String, String>> errors = errorsFor(ex);
            if (!errors.isEmpty()) {
                problem.setProperty("errors", errors);
            }
        }
        // 4xx are the caller's mistakes: one line, no stack trace. 5xx are ours: full stack trace.
        if (statusCode.is5xxServerError()) {
            log.error("Request failed with {}", statusCode, ex);
        } else {
            log.info("Request rejected with {}: {}", statusCode, ex.getMessage());
        }
        return response;
    }

    private static ErrorCode codeFor(Exception ex, HttpStatusCode status) {
        if (ex instanceof SchedulerException se) {
            return se.getErrorCode();
        }
        if (ex instanceof MethodArgumentNotValidException) {
            return ErrorCode.VALIDATION_FAILED;
        }
        if (ex instanceof HandlerMethodValidationException || ex instanceof TypeMismatchException
                || ex instanceof MissingServletRequestParameterException) {
            return ErrorCode.INVALID_PARAMETER;
        }
        if (ex instanceof MissingRequestHeaderException) {
            return ErrorCode.MISSING_HEADER;
        }
        if (ex instanceof HttpMessageNotReadableException) {
            return ErrorCode.MALFORMED_REQUEST;
        }
        if (status.value() == HttpStatus.SERVICE_UNAVAILABLE.value()) {
            return ErrorCode.SERVICE_UNAVAILABLE;
        }
        if (status.is5xxServerError()) {
            return ErrorCode.INTERNAL_ERROR;
        }
        return ErrorCode.HTTP_ERROR;
    }

    /** Field-level detail for validation problems: which input was wrong and why. */
    private static List<Map<String, String>> errorsFor(Exception ex) {
        List<Map<String, String>> errors = new ArrayList<>();
        if (ex instanceof MethodArgumentNotValidException invalid) {
            invalid.getBindingResult().getFieldErrors()
                    .forEach(e -> errors.add(Map.of("field", e.getField(), "message", String.valueOf(e.getDefaultMessage()))));
        } else if (ex instanceof HandlerMethodValidationException invalid) {
            invalid.getParameterValidationResults().forEach(result -> {
                String name = result.getMethodParameter().getParameterName();
                result.getResolvableErrors().forEach(e -> errors.add(
                        Map.of("field", String.valueOf(name), "message", String.valueOf(e.getDefaultMessage()))));
            });
        } else if (ex instanceof MethodArgumentTypeMismatchException mismatch) {
            errors.add(Map.of("field", mismatch.getName(), "message", "has an invalid format"));
        } else if (ex instanceof MissingServletRequestParameterException missing) {
            errors.add(Map.of("field", missing.getParameterName(), "message", "is required"));
        }
        return errors;
    }
}
