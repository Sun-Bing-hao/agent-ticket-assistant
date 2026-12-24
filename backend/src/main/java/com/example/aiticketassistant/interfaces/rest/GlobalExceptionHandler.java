package com.example.aiticketassistant.interfaces.rest;

import com.example.aiticketassistant.domain.shared.ConflictException;
import com.example.aiticketassistant.domain.shared.DomainException;
import com.example.aiticketassistant.domain.shared.NotFoundException;
import com.example.aiticketassistant.domain.shared.RateLimitExceededException;
import jakarta.validation.ConstraintViolationException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.MessageSourceResolvable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.BindException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.bind.support.WebExchangeBindException;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.ServerWebInputException;

@RestControllerAdvice
public class GlobalExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(NotFoundException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public Map<String, Object> notFound(NotFoundException ex, ServerWebExchange exchange) {
        return body("NOT_FOUND", ex.getMessage(), exchange);
    }

    @ExceptionHandler(WebExchangeBindException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, Object> webExchangeBind(WebExchangeBindException ex, ServerWebExchange exchange) {
        String details = ex.getFieldErrors().stream()
                .map(err -> err.getField() + ": " + err.getDefaultMessage())
                .collect(Collectors.joining("; "));
        return body("VALIDATION_ERROR", details.isBlank() ? "Request validation failed" : details, exchange);
    }

    @ExceptionHandler(HandlerMethodValidationException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, Object> methodValidation(HandlerMethodValidationException ex, ServerWebExchange exchange) {
        String details = ex.getAllValidationResults().stream()
                .flatMap(result -> result.getResolvableErrors().stream())
                .map(MessageSourceResolvable::getDefaultMessage)
                .filter(msg -> msg != null && !msg.isBlank())
                .collect(Collectors.joining("; "));
        return body("VALIDATION_ERROR", details.isBlank() ? "Parameter validation failed" : details, exchange);
    }

    @ExceptionHandler(ConstraintViolationException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, Object> constraintViolation(ConstraintViolationException ex, ServerWebExchange exchange) {
        String details = ex.getConstraintViolations().stream()
                .map(v -> v.getMessage())
                .collect(Collectors.joining("; "));
        return body("VALIDATION_ERROR", details.isBlank() ? ex.getMessage() : details, exchange);
    }

    @ExceptionHandler(ServerWebInputException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, Object> webInput(ServerWebInputException ex, ServerWebExchange exchange) {
        String message = (ex.getReason() == null || ex.getReason().isBlank()) ? ex.getMessage() : ex.getReason();
        return body("BAD_REQUEST", message, exchange);
    }

    @ExceptionHandler(ConflictException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public Map<String, Object> conflict(ConflictException ex, ServerWebExchange exchange) {
        return body("CONFLICT", ex.getMessage(), exchange);
    }

    @ExceptionHandler(RateLimitExceededException.class)
    public ResponseEntity<Map<String, Object>> rateLimited(RateLimitExceededException ex, ServerWebExchange exchange) {
        Map<String, Object> payload = body("RATE_LIMITED", ex.getMessage(), exchange);
        payload.put("retryAfterSeconds", ex.retryAfterSeconds());
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, String.valueOf(ex.retryAfterSeconds()))
                .body(payload);
    }

    @ExceptionHandler({DomainException.class, IllegalArgumentException.class, BindException.class})
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, Object> badRequest(Exception ex, ServerWebExchange exchange) {
        return body("BAD_REQUEST", ex.getMessage(), exchange);
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Map<String, Object>> responseStatus(ResponseStatusException ex, ServerWebExchange exchange) {
        String code = ex.getStatusCode().value() == 404 ? "NOT_FOUND" : "HTTP_" + ex.getStatusCode().value();
        String message = (ex.getReason() == null || ex.getReason().isBlank()) ? ex.getStatusCode().toString() : ex.getReason();
        return ResponseEntity.status(ex.getStatusCode()).body(body(code, message, exchange));
    }

    @ExceptionHandler(TimeoutException.class)
    @ResponseStatus(HttpStatus.GATEWAY_TIMEOUT)
    public Map<String, Object> timeout(TimeoutException ex, ServerWebExchange exchange) {
        log.warn("Request timed out on {}: {}", pathOf(exchange), ex.getMessage());
        return body("UPSTREAM_TIMEOUT", "Upstream service or database operation timed out", exchange);
    }

    @ExceptionHandler(Exception.class)
    @ResponseStatus(HttpStatus.INTERNAL_SERVER_ERROR)
    public Map<String, Object> error(Exception ex, ServerWebExchange exchange) {
        log.error("Unhandled server exception on {}", pathOf(exchange), ex);
        return body("INTERNAL_ERROR", "Unexpected server error", exchange);
    }

    private Map<String, Object> body(String code, String message, ServerWebExchange exchange) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("code", code);
        payload.put("message", message == null ? "" : message);
        payload.put("path", pathOf(exchange));
        payload.put("timestamp", Instant.now());
        return payload;
    }

    private String pathOf(ServerWebExchange exchange) {
        if (exchange == null || exchange.getRequest() == null) {
            return "";
        }
        return exchange.getRequest().getPath().value();
    }
}
