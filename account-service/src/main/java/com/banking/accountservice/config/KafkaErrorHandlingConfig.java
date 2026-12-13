package com.banking.accountservice.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

import com.banking.accountservice.exception.AccountNotFoundException;
import com.banking.accountservice.exception.InvalidAmountException;

/** Retry 3 times (1s apart), then park the record on "&lt;topic&gt;.DLT". Spring Boot wires this bean into every listener. */
@Configuration
public class KafkaErrorHandlingConfig {

    @Bean
    public DefaultErrorHandler kafkaErrorHandler(KafkaOperations<Object, Object> template) {
        DefaultErrorHandler handler =
                new DefaultErrorHandler(new DeadLetterPublishingRecoverer(template), new FixedBackOff(1000L, 3L));
        // Retrying cannot fix malformed events or unknown accounts; send them straight to the DLT.
        handler.addNotRetryableExceptions(
                IllegalArgumentException.class, AccountNotFoundException.class, InvalidAmountException.class);
        return handler;
    }
}
