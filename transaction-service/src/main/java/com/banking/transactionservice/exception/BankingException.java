package com.banking.transactionservice.exception;

import org.springframework.http.HttpStatus;

/** Base class for business errors that map cleanly to an HTTP status. */
public class BankingException extends RuntimeException {

    private final HttpStatus status;

    public BankingException(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }

    public HttpStatus getStatus() {
        return status;
    }
}
