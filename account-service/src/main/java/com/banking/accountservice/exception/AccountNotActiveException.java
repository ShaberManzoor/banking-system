package com.banking.accountservice.exception;

import org.springframework.http.HttpStatus;

public class AccountNotActiveException extends BankingException {
    public AccountNotActiveException(String accountNumber) {
        super(HttpStatus.CONFLICT, "Account is not active: " + accountNumber);
    }
}
