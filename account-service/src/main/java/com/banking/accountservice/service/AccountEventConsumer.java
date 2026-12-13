package com.banking.accountservice.service;

import java.math.BigDecimal;
import java.util.Map;

import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Exceptions are deliberately NOT caught: the container's DefaultErrorHandler retries with back-off and then
 * publishes the record to "&lt;topic&gt;.DLT", so a failure is never silently lost.
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class AccountEventConsumer {

    private final AccountService accountService;

    /** Credits the receiver once per transaction (idempotent on "credit:&lt;transactionId&gt;"). */
    @KafkaListener(topics = "transaction.completed")
    public void consumeTransactionCompleted(@Payload Map<String, Object> payload) {
        String transactionId = required(payload, "transactionId");
        String receiver = required(payload, "receiverAccountNumber");
        BigDecimal amount = new BigDecimal(required(payload, "amount"));

        log.info("Crediting receiver for transaction {}", transactionId);
        accountService.creditBalance(receiver, amount, "credit:" + transactionId, null);
    }

    @KafkaListener(topics = "fraud.detected")
    public void consumeFraudDetected(@Payload Map<String, Object> payload) {
        String accountNumber = required(payload, "accountNumber");
        log.warn("Fraud detected - blocking account {}", accountNumber);
        accountService.blockAccount(accountNumber);
    }

    private static String required(Map<String, Object> payload, String field) {
        Object value = payload.get(field);
        if (value == null) {
            throw new IllegalArgumentException("Event is missing required field: " + field);
        }
        return value.toString();
    }
}
