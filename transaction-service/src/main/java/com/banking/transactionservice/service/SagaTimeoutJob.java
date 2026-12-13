package com.banking.transactionservice.service;

import java.time.LocalDateTime;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.banking.transactionservice.entity.Transaction;
import com.banking.transactionservice.entity.TransactionStatus;
import com.banking.transactionservice.repository.TransactionRepository;

import lombok.extern.slf4j.Slf4j;

/**
 * Safety net for sagas that stall (a consumer was down, an event was lost, a service crashed mid-saga). Stale
 * transfers are refunded and closed. Each expiry is idempotent and guarded by optimistic locking, so running
 * several instances is safe (add ShedLock later to avoid redundant work).
 */
@Component
@Slf4j
public class SagaTimeoutJob {

    private final TransactionRepository repository;
    private final TransactionService service;
    private final long staleAfterSeconds;
    private final long otpTtlMinutes;

    public SagaTimeoutJob(
            TransactionRepository repository,
            TransactionService service,
            @Value("${transaction.saga.stale-after-seconds}") long staleAfterSeconds,
            @Value("${transaction.otp.ttl-minutes}") long otpTtlMinutes) {
        this.repository = repository;
        this.service = service;
        this.staleAfterSeconds = staleAfterSeconds;
        this.otpTtlMinutes = otpTtlMinutes;
    }

    @Scheduled(fixedDelayString = "${transaction.saga.sweep-interval-ms}")
    public void sweep() {
        LocalDateTime now = LocalDateTime.now();

        expire(repository.findByStatusInAndCreatedAtBefore(
                List.of(TransactionStatus.PENDING, TransactionStatus.PROCESSING),
                now.minusSeconds(staleAfterSeconds)),
                "Timed out before the fraud check completed - refunded");

        expire(repository.findByStatusInAndCreatedAtBefore(
                List.of(TransactionStatus.PENDING_VERIFICATION),
                now.minusMinutes(otpTtlMinutes).minusSeconds(staleAfterSeconds)),
                "Verification window elapsed - refunded");
    }

    private void expire(List<Transaction> stale, String reason) {
        for (Transaction t : stale) {
            try {
                service.expireStale(t.getId(), reason);
            } catch (Exception e) {
                // Leave it for the next sweep; one bad record must not block the rest.
                log.error("Could not expire transaction {}: {}", t.getId(), e.getMessage());
            }
        }
    }
}
