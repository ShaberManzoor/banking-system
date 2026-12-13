package com.banking.transactionservice.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;

import com.banking.transactionservice.client.AccountServiceClient;
import com.banking.transactionservice.dto.AccountSummary;
import com.banking.transactionservice.dto.TransactionResponse;
import com.banking.transactionservice.dto.TransferRequest;
import com.banking.transactionservice.entity.Transaction;
import com.banking.transactionservice.entity.TransactionStatus;
import com.banking.transactionservice.entity.TransactionType;
import com.banking.transactionservice.event.TransactionCompletedEvent;
import com.banking.transactionservice.event.TransactionInitiatedEvent;
import com.banking.transactionservice.exception.InvalidOtpException;
import com.banking.transactionservice.exception.InvalidTransactionStateException;
import com.banking.transactionservice.exception.InvalidTransferException;
import com.banking.transactionservice.exception.TransactionNotFoundException;
import com.banking.transactionservice.repository.TransactionRepository;

import lombok.extern.slf4j.Slf4j;

/**
 * Orchestrates the transfer saga.
 *
 * <pre>
 *  PENDING ──debit──▶ PROCESSING ──fraud clean──────────────▶ COMPLETED
 *     │                   │
 *     │ debit fails       └──fraud flag──▶ PENDING_VERIFICATION ──OTP ok──▶ COMPLETED
 *     ▼                                          │
 *   FAILED                                       ├─OTP expired / timeout─▶ FAILED (refunded)
 *                                                └─too many wrong OTPs──▶ FLAGGED (refunded, account blocked)
 * </pre>
 *
 * Every money movement carries an idempotency key ("debit:&lt;id&gt;", "refund:&lt;id&gt;") so retries are safe, and
 * the remote calls run OUTSIDE database transactions so a DB failure can never roll back money that already moved.
 */
@Service
@Slf4j
public class TransactionService {

    static final String TRANSACTION_INITIATED = "transaction.initiated";
    static final String TRANSACTION_COMPLETED = "transaction.completed";
    static final String TRANSACTION_REFUNDED = "transaction.refunded";
    static final String FRAUD_DETECTED = "fraud.detected";
    static final String OTP_GENERATED = "transaction.otp.generated";

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final TransactionRepository repository;
    private final AccountServiceClient accounts;
    private final EventPublisher events;
    private final RedisTemplate<String, String> redis;
    private final TransactionOperations tx;

    private final int otpTtlMinutes;
    private final int maxOtpAttempts;

    public TransactionService(
            TransactionRepository repository,
            AccountServiceClient accounts,
            EventPublisher events,
            RedisTemplate<String, String> redis,
            TransactionOperations tx,
            @Value("${transaction.otp.ttl-minutes}") int otpTtlMinutes,
            @Value("${transaction.otp.max-attempts}") int maxOtpAttempts) {
        this.repository = repository;
        this.accounts = accounts;
        this.events = events;
        this.redis = redis;
        this.tx = tx;
        this.otpTtlMinutes = otpTtlMinutes;
        this.maxOtpAttempts = maxOtpAttempts;
    }

    public static String otpKey(String transactionId) {
        return "verification.otp:" + transactionId;
    }

    static String attemptsKey(String transactionId) {
        return "verification.attempts:" + transactionId;
    }

    // ------------------------------------------------------------------ transfer

    public TransactionResponse transfer(TransferRequest request) {
        if (request.getSenderAccountNumber().equals(request.getReceiverAccountNumber())) {
            throw new InvalidTransferException("Sender and receiver must be different accounts");
        }

        AccountSummary sender = accounts.getAccount(request.getSenderAccountNumber());
        AccountSummary receiver = accounts.getAccount(request.getReceiverAccountNumber());
        if (!"ACTIVE".equals(sender.status())) {
            throw new InvalidTransferException("Sender account is not active");
        }
        if ("CLOSED".equals(receiver.status())) {
            throw new InvalidTransferException("Receiver account is closed");
        }

        // Step 0: record the intent BEFORE moving any money, so there is always a row to recover from.
        Transaction pending = tx.execute(status -> {
            Transaction t = new Transaction();
            t.setSenderAccountNumber(request.getSenderAccountNumber());
            t.setReceiverAccountNumber(request.getReceiverAccountNumber());
            t.setAmount(request.getAmount());
            t.setType(TransactionType.TRANSFER);
            t.setStatus(TransactionStatus.PENDING);
            t.setDescription(request.getDescription());
            t.setReferenceNumber(UUID.randomUUID().toString());
            return repository.save(t);
        });
        String id = pending.getId();
        log.info("Saga {} started", id);

        // Step 1: debit the sender (idempotent, so a retry after a timeout cannot double-debit).
        try {
            accounts.deductBalance(pending.getSenderAccountNumber(), pending.getAmount(), "debit:" + id);
        } catch (RuntimeException e) {
            markFailed(id, "Debit failed");
            throw e;
        }

        // Step 2: move to PROCESSING and ask the fraud service to screen it.
        Transaction processing = tx.execute(status -> {
            Transaction t = require(id);
            t.setStatus(TransactionStatus.PROCESSING);
            Transaction saved = repository.save(t);
            events.publish(TRANSACTION_INITIATED, id, new TransactionInitiatedEvent(
                    id, saved.getSenderAccountNumber(), saved.getReceiverAccountNumber(),
                    saved.getAmount(), saved.getDescription()));
            return saved;
        });
        return toResponse(processing);
    }

    // ------------------------------------------------------------------ reads

    public TransactionResponse getTransaction(String transactionId) {
        return toResponse(require(transactionId));
    }

    public List<TransactionResponse> getTransactionHistory(String accountNumber) {
        return repository
                .findBySenderAccountNumberOrReceiverAccountNumberOrderByCreatedAtDesc(accountNumber, accountNumber)
                .stream().map(this::toResponse).toList();
    }

    // ------------------------------------------------------------------ saga events

    /** Fraud service says the transfer is clean. */
    public void processCleanResult(String transactionId) {
        tx.executeWithoutResult(status -> {
            Transaction t = require(transactionId);
            if (t.getStatus() != TransactionStatus.PROCESSING) {
                log.warn("Transaction {} is {} - ignoring clean result", transactionId, t.getStatus());
                return;
            }
            complete(t);
        });
    }

    /** Fraud service flagged the transfer: park it and issue an OTP. */
    public void startVerification(String transactionId, String accountNumber, String reason, Object amount) {
        tx.executeWithoutResult(status -> {
            Transaction t = require(transactionId);
            if (t.getStatus() != TransactionStatus.PROCESSING) {
                log.warn("Transaction {} is {} - not requesting OTP", transactionId, t.getStatus());
                return;
            }
            String otp = generateOtp();
            redis.opsForValue().set(otpKey(transactionId), otp, Duration.ofMinutes(otpTtlMinutes));
            redis.delete(attemptsKey(transactionId));

            t.setStatus(TransactionStatus.PENDING_VERIFICATION);
            repository.save(t);

            Map<String, Object> event = new HashMap<>();
            event.put("transactionId", transactionId);
            event.put("accountNumber", accountNumber);
            event.put("reason", reason);
            event.put("otp", otp);
            event.put("amount", amount);
            events.publish(OTP_GENERATED, transactionId, event);
            log.info("OTP issued for transaction {} (valid {} min)", transactionId, otpTtlMinutes);
        });
    }

    // ------------------------------------------------------------------ OTP verification

    public TransactionResponse verifyOtp(String transactionId, String otp) {
        Transaction t = require(transactionId);
        if (t.getStatus() != TransactionStatus.PENDING_VERIFICATION) {
            throw new InvalidTransactionStateException(
                    "Transaction is " + t.getStatus() + "; OTP verification is not applicable");
        }

        String stored = redis.opsForValue().get(otpKey(transactionId));
        if (stored == null) {
            log.warn("OTP expired for transaction {}", transactionId);
            return toResponse(refundAndClose(t, TransactionStatus.FAILED,
                    "OTP expired - transfer cancelled and refunded", false));
        }

        if (!constantTimeEquals(stored, otp)) {
            long attempts = incrementAttempts(transactionId);
            if (attempts >= maxOtpAttempts) {
                log.warn("Too many wrong OTPs for transaction {} - blocking account and refunding", transactionId);
                redis.delete(otpKey(transactionId));
                return toResponse(refundAndClose(t, TransactionStatus.FLAGGED,
                        "Too many incorrect OTP attempts - account blocked for security", true));
            }
            throw new InvalidOtpException((int) (maxOtpAttempts - attempts));
        }

        // Atomically consume the OTP: if two requests race with the right code, only one wins.
        if (!Boolean.TRUE.equals(redis.delete(otpKey(transactionId)))) {
            throw new InvalidTransactionStateException("OTP has already been used");
        }
        redis.delete(attemptsKey(transactionId));

        return toResponse(tx.execute(status -> complete(t)));
    }

    private long incrementAttempts(String transactionId) {
        Long attempts = redis.opsForValue().increment(attemptsKey(transactionId));
        if (attempts != null && attempts == 1L) {
            redis.expire(attemptsKey(transactionId), Duration.ofMinutes(otpTtlMinutes));
        }
        return attempts == null ? 1L : attempts;
    }

    // ------------------------------------------------------------------ compensation

    /** Called by the sweeper for sagas that never finished (a service was down, an event was lost, ...). */
    public void expireStale(String transactionId, String reason) {
        Transaction t = require(transactionId);
        switch (t.getStatus()) {
            case PENDING, PROCESSING, PENDING_VERIFICATION -> {
                log.warn("Expiring stale transaction {} ({})", transactionId, t.getStatus());
                redis.delete(otpKey(transactionId));
                refundAndClose(t, TransactionStatus.FAILED, reason, false);
            }
            default -> log.debug("Transaction {} already {}", transactionId, t.getStatus());
        }
    }

    /**
     * Refunds the sender, then records the final state and announces it. The refund is idempotent and only reverses
     * a debit that really happened, so it is safe to call even when the outcome of the original debit is unknown.
     */
    private Transaction refundAndClose(Transaction t, TransactionStatus finalStatus, String reason, boolean blockSender) {
        String id = t.getId();
        accounts.creditBalance(t.getSenderAccountNumber(), t.getAmount(), "refund:" + id, "debit:" + id);

        return tx.execute(status -> {
            t.setStatus(finalStatus);
            t.setFailureReason(reason);
            Transaction saved = repository.save(t); // optimistic lock rejects a concurrent state change

            if (blockSender) {
                Map<String, Object> fraud = new HashMap<>();
                fraud.put("transactionId", id);
                fraud.put("accountNumber", t.getSenderAccountNumber());
                fraud.put("reason", reason);
                events.publish(FRAUD_DETECTED, id, fraud);
            }
            Map<String, Object> refund = new HashMap<>();
            refund.put("transactionId", id);
            refund.put("senderAccountNumber", t.getSenderAccountNumber());
            refund.put("amount", t.getAmount());
            refund.put("reason", reason);
            events.publish(TRANSACTION_REFUNDED, id, refund);

            log.info("Transaction {} closed as {} and refunded", id, finalStatus);
            return saved;
        });
    }

    private void markFailed(String id, String reason) {
        tx.executeWithoutResult(status -> {
            Transaction t = require(id);
            if (t.getStatus() == TransactionStatus.PENDING) {
                t.setStatus(TransactionStatus.FAILED);
                t.setFailureReason(reason);
                repository.save(t);
            }
        });
    }

    /** Must run inside a transaction. */
    private Transaction complete(Transaction t) {
        t.setStatus(TransactionStatus.COMPLETED);
        t.setCompletedAt(LocalDateTime.now());
        Transaction saved = repository.save(t);
        events.publish(TRANSACTION_COMPLETED, t.getId(), new TransactionCompletedEvent(
                t.getId(), t.getSenderAccountNumber(), t.getReceiverAccountNumber(),
                t.getAmount(), t.getDescription()));
        log.info("Transaction {} completed", t.getId());
        return saved;
    }

    // ------------------------------------------------------------------ helpers

    static String generateOtp() {
        return String.format("%06d", SECURE_RANDOM.nextInt(1_000_000));
    }

    private static boolean constantTimeEquals(String a, String b) {
        return b != null && MessageDigest.isEqual(
                a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    private Transaction require(String id) {
        return repository.findById(id).orElseThrow(() -> new TransactionNotFoundException(id));
    }

    private TransactionResponse toResponse(Transaction t) {
        TransactionResponse r = new TransactionResponse();
        r.setId(t.getId());
        r.setSenderAccountNumber(t.getSenderAccountNumber());
        r.setReceiverAccountNumber(t.getReceiverAccountNumber());
        r.setAmount(t.getAmount());
        r.setType(t.getType());
        r.setStatus(t.getStatus());
        r.setDescription(t.getDescription());
        r.setFailureReason(t.getFailureReason());
        r.setReferenceNumber(t.getReferenceNumber());
        r.setCreatedAt(t.getCreatedAt());
        return r;
    }
}
