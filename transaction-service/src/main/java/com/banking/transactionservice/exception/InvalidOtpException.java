package com.banking.transactionservice.exception;

import org.springframework.http.HttpStatus;

public class InvalidOtpException extends BankingException {
    public InvalidOtpException(int attemptsRemaining) {
        super(HttpStatus.UNAUTHORIZED, "Invalid OTP. Attempts remaining: " + attemptsRemaining);
    }
}
