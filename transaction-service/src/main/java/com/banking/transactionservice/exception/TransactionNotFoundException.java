package com.banking.transactionservice.exception;

import org.springframework.http.HttpStatus;

public class TransactionNotFoundException extends BankingException {
    public TransactionNotFoundException(String id) {
        super(HttpStatus.NOT_FOUND, "Transaction not found: " + id);
    }
}
