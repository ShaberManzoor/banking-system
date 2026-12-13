package com.banking.accountservice.exception;

import org.springframework.http.HttpStatus;

public class InvalidAmountException extends BankingException {
    public InvalidAmountException(String message) {
        super(HttpStatus.BAD_REQUEST, message);
    }
}
