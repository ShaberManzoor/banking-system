package com.banking.transactionservice.service;

import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Publishes Kafka events only AFTER the surrounding database transaction commits, so a rolled-back transaction can
 * never announce something that did not happen. (Remaining gap: a crash between commit and send. Closing it fully
 * needs the transactional-outbox pattern; see the roadmap in the README.)
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class EventPublisher {

    private final KafkaTemplate<String, Object> kafkaTemplate;

    public void publish(String topic, String key, Object payload) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    send(topic, key, payload);
                }
            });
        } else {
            send(topic, key, payload);
        }
    }

    private void send(String topic, String key, Object payload) {
        kafkaTemplate.send(topic, key, payload).whenComplete((result, error) -> {
            if (error != null) {
                log.error("Failed to publish event to {} (key={}): {}", topic, key, error.getMessage());
            }
        });
    }
}
