package com.banking.transactionservice.service;

import java.util.Map;

import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.stereotype.Service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Thin adapter from Kafka to the saga. Errors propagate to the container's DefaultErrorHandler
 * (retry, then dead-letter topic) instead of being swallowed.
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class TransactionEventConsumer {

    private final TransactionService transactionService;

    @KafkaListener(topics = "verification.required")
    public void consumeVerificationRequired(@Payload Map<String, Object> payload) {
        String transactionId = required(payload, "transactionId");
        String accountNumber = required(payload, "accountNumber");
        String reason = String.valueOf(payload.getOrDefault("reason", "Suspicious activity"));
        log.info("Verification required for transaction {}", transactionId);
        transactionService.startVerification(transactionId, accountNumber, reason, payload.get("amount"));
    }

    @KafkaListener(topics = "fraud.check.clean")
    public void consumeFraudCheckClean(@Payload Map<String, Object> payload) {
        transactionService.processCleanResult(required(payload, "transactionId"));
    }

    private static String required(Map<String, Object> payload, String field) {
        Object value = payload.get(field);
        if (value == null) {
            throw new IllegalArgumentException("Event is missing required field: " + field);
        }
        return value.toString();
    }
}
