package com.banking.transactionservice.exception;

import java.time.Instant;
import java.util.stream.Collectors;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import feign.FeignException;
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

    @ExceptionHandler(BankingException.class)
    public ResponseEntity<ApiError> handleBanking(BankingException e) {
        return ApiError.of(e.getStatus(), e.getMessage());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiError> handleValidation(MethodArgumentNotValidException e) {
        String message = e.getBindingResult().getFieldErrors().stream()
                .map(f -> f.getField() + ": " + f.getDefaultMessage())
                .collect(Collectors.joining("; "));
        return ApiError.of(HttpStatus.BAD_REQUEST, message);
    }

    /** The account service rejected the call (not found, insufficient funds, blocked, ...). Relay its status. */
    @ExceptionHandler(FeignException.class)
    public ResponseEntity<ApiError> handleFeign(FeignException e) {
        HttpStatus status = e.status() >= 400 && e.status() < 500
                ? HttpStatus.valueOf(e.status()) : HttpStatus.BAD_GATEWAY;
        log.warn("Account service call failed with status {}", e.status());
        return ApiError.of(status, status.is4xxClientError()
                ? "Account service rejected the request" : "Account service unavailable");
    }

    @ExceptionHandler(ObjectOptimisticLockingFailureException.class)
    public ResponseEntity<ApiError> handleConcurrentUpdate(ObjectOptimisticLockingFailureException e) {
        return ApiError.of(HttpStatus.CONFLICT, "The transaction was modified concurrently; retry");
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiError> handleUnexpected(Exception e) {
        log.error("Unhandled error", e);
        return ApiError.of(HttpStatus.INTERNAL_SERVER_ERROR, "Unexpected error");
    }
}
