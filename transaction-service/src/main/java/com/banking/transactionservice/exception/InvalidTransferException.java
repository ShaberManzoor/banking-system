package com.banking.transactionservice.exception;

import org.springframework.http.HttpStatus;

public class InvalidTransferException extends BankingException {
    public InvalidTransferException(String message) {
        super(HttpStatus.BAD_REQUEST, message);
    }
}
