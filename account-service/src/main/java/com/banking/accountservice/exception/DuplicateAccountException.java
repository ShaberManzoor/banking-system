package com.banking.accountservice.exception;

import org.springframework.http.HttpStatus;

public class DuplicateAccountException extends BankingException {
    public DuplicateAccountException(String email) {
        super(HttpStatus.CONFLICT, "Account already exists for email: " + email);
    }
}
