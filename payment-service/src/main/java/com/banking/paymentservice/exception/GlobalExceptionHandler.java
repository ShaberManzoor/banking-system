package com.banking.paymentservice.exception;

import java.time.Instant;
import java.util.stream.Collectors;

import org.json.JSONException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import com.razorpay.RazorpayException;

import lombok.extern.slf4j.Slf4j;

@RestControllerAdvice
@Slf4j
public class GlobalExceptionHandler {

    public record ApiError(Instant timestamp, int status, String error, String message) {
        static ResponseEntity<ApiError> of(HttpStatus status, String message) {
            return ResponseEntity.status(status)
                    .body(new ApiError(Instant.now(), status.value(), status.getReasonPhrase(), message));
        }
    }

    @ExceptionHandler(PaymentException.class)
    public ResponseEntity<ApiError> handlePayment(PaymentException e) {
        return ApiError.of(e.getStatus(), e.getMessage());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiError> handleValidation(MethodArgumentNotValidException e) {
        String message = e.getBindingResult().getFieldErrors().stream()
                .map(f -> f.getField() + ": " + f.getDefaultMessage())
                .collect(Collectors.joining("; "));
        return ApiError.of(HttpStatus.BAD_REQUEST, message);
    }

    @ExceptionHandler(JSONException.class)
    public ResponseEntity<ApiError> handleMalformedJson(JSONException e) {
        return ApiError.of(HttpStatus.BAD_REQUEST, "Malformed webhook payload");
    }

    @ExceptionHandler(RazorpayException.class)
    public ResponseEntity<ApiError> handleRazorpay(RazorpayException e) {
        log.error("Razorpay call failed: {}", e.getMessage());
        return ApiError.of(HttpStatus.BAD_GATEWAY, "Payment provider error");
    }

    /** Duplicate webhook deliveries racing each other: let the provider retry; the retry becomes a no-op. */
    @ExceptionHandler(ObjectOptimisticLockingFailureException.class)
    public ResponseEntity<ApiError> handleConcurrentUpdate(ObjectOptimisticLockingFailureException e) {
        return ApiError.of(HttpStatus.CONFLICT, "Concurrent update; retry");
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiError> handleUnexpected(Exception e) {
        log.error("Unhandled error", e);
        return ApiError.of(HttpStatus.INTERNAL_SERVER_ERROR, "Unexpected error");
    }
}
