package com.banking.transactionservice.exception;

import org.springframework.http.HttpStatus;

public class InvalidTransactionStateException extends BankingException {
    public InvalidTransactionStateException(String message) {
        super(HttpStatus.CONFLICT, message);
    }
}
