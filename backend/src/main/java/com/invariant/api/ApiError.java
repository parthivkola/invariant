package com.invariant.api;

import java.io.IOException;
import java.util.List;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.ResponseEntity;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import tools.jackson.databind.json.JsonMapper;

public final class ApiError extends RuntimeException {
    public static final String CORRELATION = "X-Correlation-Id";

    private final int status;
    private final String code;
    private final List<Detail> details;
    private final Integer retryAfter;

    public ApiError(int status, String code, String message) {
        this(status, code, message, List.of());
    }

    private ApiError(int status, String code, String message, List<Detail> details) {
        this(status, code, message, details, null);
    }

    private ApiError(int status, String code, String message, List<Detail> details, Integer retryAfter) {
        super(message);
        this.status = status;
        this.code = code;
        this.details = details;
        this.retryAfter = retryAfter;
    }

    public static ApiError invalid(String path, String code) {
        return new ApiError(422, "VALIDATION_FAILED", "Review the highlighted fields.", List.of(new Detail(path, code)));
    }

    public static ApiError rateLimited(int seconds) {
        return new ApiError(429, "RATE_LIMITED", "Wait before polling for another task.", List.of(), seconds);
    }

    public List<Detail> details() {
        return details;
    }

    public static ApiError notFound() {
        return new ApiError(404, "RESOURCE_NOT_FOUND", "Resource not found.");
    }

    public static ApiError invalidCredential() {
        return new ApiError(401, "INVALID_CREDENTIAL", "A valid workspace session is required.");
    }

    public static ApiError forbidden() {
        return new ApiError(403, "FORBIDDEN", "This credential or CSRF token cannot authorize the request.");
    }

    private Body body(HttpServletRequest request) {
        return new Body(code, getMessage(), (String) request.getAttribute(CORRELATION), details);
    }

    public void write(HttpServletRequest request, HttpServletResponse response, JsonMapper mapper) throws IOException {
        response.setStatus(status);
        if (retryAfter != null) {
            response.setHeader("Retry-After", retryAfter.toString());
        }
        response.setContentType("application/json");
        mapper.writeValue(response.getOutputStream(), body(request));
    }

    public record Detail(String path, String code) {}
    public record Body(String code, String message, String correlationId, List<Detail> details) {}

    @RestControllerAdvice
    static class ErrorAdvice {
        @ExceptionHandler(ApiError.class)
        ResponseEntity<Body> apiError(ApiError error, HttpServletRequest request) {
            var response = ResponseEntity.status(error.status);
            if (error.retryAfter != null) {
                response.header("Retry-After", error.retryAfter.toString());
            }
            return response.body(error.body(request));
        }

        @ExceptionHandler({NoResourceFoundException.class, NoHandlerFoundException.class})
        ResponseEntity<Body> notFound(HttpServletRequest request) {
            return apiError(ApiError.notFound(), request);
        }

        @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
        ResponseEntity<Body> media(HttpServletRequest request) {
            return apiError(new ApiError(415, "UNSUPPORTED_MEDIA_TYPE", "Use application/json."), request);
        }

        @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
        ResponseEntity<Body> method(HttpRequestMethodNotSupportedException error, HttpServletRequest request) {
            return ResponseEntity.status(405).headers(error.getHeaders())
                    .body(new ApiError(405, "METHOD_NOT_ALLOWED", "Method not allowed.").body(request));
        }

        @ExceptionHandler({DataAccessResourceFailureException.class, CannotCreateTransactionException.class})
        ResponseEntity<Body> database(HttpServletRequest request) {
            return apiError(new ApiError(503, "SERVICE_UNAVAILABLE", "The database is temporarily unavailable."), request);
        }
    }
}
