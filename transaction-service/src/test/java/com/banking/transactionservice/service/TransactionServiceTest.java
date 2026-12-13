package com.banking.transactionservice.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.transaction.support.TransactionOperations;

import com.banking.transactionservice.client.AccountServiceClient;
import com.banking.transactionservice.dto.AccountSummary;
import com.banking.transactionservice.dto.TransactionResponse;
import com.banking.transactionservice.dto.TransferRequest;
import com.banking.transactionservice.entity.Transaction;
import com.banking.transactionservice.entity.TransactionStatus;
import com.banking.transactionservice.exception.InvalidOtpException;
import com.banking.transactionservice.exception.InvalidTransactionStateException;
import com.banking.transactionservice.exception.InvalidTransferException;
import com.banking.transactionservice.repository.TransactionRepository;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TransactionServiceTest {

    private static final String ALICE = "111111111111";
    private static final String BOB = "222222222222";

    @Mock TransactionRepository repository;
    @Mock AccountServiceClient accounts;
    @Mock EventPublisher events;
    @Mock RedisTemplate<String, String> redis;
    @Mock ValueOperations<String, String> valueOps;

    private TransactionService service;

    @BeforeEach
    void setUp() {
        when(redis.opsForValue()).thenReturn(valueOps);
        when(repository.save(any(Transaction.class))).thenAnswer(i -> {
            Transaction t = i.getArgument(0);
            if (t.getId() == null) {
                t.setId("tx-1");
            }
            return t;
        });
        service = new TransactionService(repository, accounts, events, redis,
                TransactionOperations.withoutTransaction(), 5, 3);
    }

    private TransferRequest request(String from, String to, String amount) {
        return new TransferRequest(from, to, new BigDecimal(amount), "test");
    }

    private Transaction txIn(TransactionStatus status) {
        Transaction t = new Transaction();
        t.setId("tx-1");
        t.setSenderAccountNumber(ALICE);
        t.setReceiverAccountNumber(BOB);
        t.setAmount(new BigDecimal("500.00"));
        t.setStatus(status);
        when(repository.findById("tx-1")).thenReturn(Optional.of(t));
        return t;
    }

    // ---------------------------------------------------------------- transfer

    @Test
    void transferToSameAccountIsRejected() {
        assertThrows(InvalidTransferException.class, () -> service.transfer(request(ALICE, ALICE, "10")));
        verify(accounts, never()).deductBalance(anyString(), any(), anyString());
    }

    @Test
    void transferFromInactiveAccountIsRejectedBeforeAnyMoneyMoves() {
        when(accounts.getAccount(ALICE)).thenReturn(new AccountSummary(ALICE, "BLOCKED"));
        when(accounts.getAccount(BOB)).thenReturn(new AccountSummary(BOB, "ACTIVE"));

        assertThrows(InvalidTransferException.class, () -> service.transfer(request(ALICE, BOB, "10")));
        verify(accounts, never()).deductBalance(anyString(), any(), anyString());
    }

    @Test
    void successfulTransferDebitsOnceAndPublishesInitiatedEvent() {
        when(accounts.getAccount(ALICE)).thenReturn(new AccountSummary(ALICE, "ACTIVE"));
        when(accounts.getAccount(BOB)).thenReturn(new AccountSummary(BOB, "ACTIVE"));
        Transaction stored = new Transaction();
        stored.setId("tx-1");
        stored.setSenderAccountNumber(ALICE);
        stored.setReceiverAccountNumber(BOB);
        stored.setAmount(new BigDecimal("10"));
        stored.setStatus(TransactionStatus.PENDING);
        when(repository.findById("tx-1")).thenReturn(Optional.of(stored));

        TransactionResponse response = service.transfer(request(ALICE, BOB, "10"));

        assertEquals(TransactionStatus.PROCESSING, response.getStatus());
        verify(accounts).deductBalance(ALICE, new BigDecimal("10"), "debit:tx-1");
        verify(events).publish(eq("transaction.initiated"), eq("tx-1"), any());
    }

    @Test
    void failedDebitMarksTransactionFailedAndRethrows() {
        when(accounts.getAccount(ALICE)).thenReturn(new AccountSummary(ALICE, "ACTIVE"));
        when(accounts.getAccount(BOB)).thenReturn(new AccountSummary(BOB, "ACTIVE"));
        Transaction stored = new Transaction();
        stored.setId("tx-1");
        stored.setStatus(TransactionStatus.PENDING);
        when(repository.findById("tx-1")).thenReturn(Optional.of(stored));
        when(accounts.deductBalance(anyString(), any(), anyString())).thenThrow(new IllegalStateException("boom"));

        assertThrows(IllegalStateException.class, () -> service.transfer(request(ALICE, BOB, "10")));

        assertEquals(TransactionStatus.FAILED, stored.getStatus());
        verify(events, never()).publish(eq("transaction.initiated"), anyString(), any());
    }

    // ---------------------------------------------------------------- fraud results

    @Test
    void cleanResultCompletesProcessingTransaction() {
        Transaction t = txIn(TransactionStatus.PROCESSING);
        service.processCleanResult("tx-1");
        assertEquals(TransactionStatus.COMPLETED, t.getStatus());
        assertNotNull(t.getCompletedAt());
        verify(events).publish(eq("transaction.completed"), eq("tx-1"), any());
    }

    @Test
    void cleanResultForNonProcessingTransactionIsIgnored() {
        Transaction t = txIn(TransactionStatus.FAILED);
        service.processCleanResult("tx-1");
        assertEquals(TransactionStatus.FAILED, t.getStatus());
        verify(events, never()).publish(eq("transaction.completed"), anyString(), any());
    }

    @Test
    void verificationIssuesSixDigitOtpWithTtl() {
        Transaction t = txIn(TransactionStatus.PROCESSING);

        service.startVerification("tx-1", ALICE, "velocity", new BigDecimal("500"));

        assertEquals(TransactionStatus.PENDING_VERIFICATION, t.getStatus());
        ArgumentCaptor<String> otp = ArgumentCaptor.forClass(String.class);
        verify(valueOps).set(eq("verification.otp:tx-1"), otp.capture(), eq(Duration.ofMinutes(5)));
        assertTrue(otp.getValue().matches("\\d{6}"));
    }

    // ---------------------------------------------------------------- OTP

    @Test
    void correctOtpCompletesAndIsSingleUse() {
        Transaction t = txIn(TransactionStatus.PENDING_VERIFICATION);
        when(valueOps.get("verification.otp:tx-1")).thenReturn("123456");
        when(redis.delete("verification.otp:tx-1")).thenReturn(true);

        TransactionResponse response = service.verifyOtp("tx-1", "123456");

        assertEquals(TransactionStatus.COMPLETED, response.getStatus());
        verify(events).publish(eq("transaction.completed"), eq("tx-1"), any());
    }

    @Test
    void secondConcurrentCorrectOtpLosesTheRace() {
        txIn(TransactionStatus.PENDING_VERIFICATION);
        when(valueOps.get("verification.otp:tx-1")).thenReturn("123456");
        when(redis.delete("verification.otp:tx-1")).thenReturn(false); // someone else already consumed it

        assertThrows(InvalidTransactionStateException.class, () -> service.verifyOtp("tx-1", "123456"));
        verify(events, never()).publish(eq("transaction.completed"), anyString(), any());
    }

    @Test
    void wrongOtpReportsRemainingAttemptsWithoutBlocking() {
        txIn(TransactionStatus.PENDING_VERIFICATION);
        when(valueOps.get("verification.otp:tx-1")).thenReturn("123456");
        when(valueOps.increment("verification.attempts:tx-1")).thenReturn(1L);

        InvalidOtpException e = assertThrows(InvalidOtpException.class, () -> service.verifyOtp("tx-1", "000000"));

        assertTrue(e.getMessage().contains("2"));
        verify(accounts, never()).creditBalance(anyString(), any(), anyString(), any());
    }

    @Test
    void thirdWrongOtpRefundsAndBlocksAccount() {
        Transaction t = txIn(TransactionStatus.PENDING_VERIFICATION);
        when(valueOps.get("verification.otp:tx-1")).thenReturn("123456");
        when(valueOps.increment("verification.attempts:tx-1")).thenReturn(3L);

        TransactionResponse response = service.verifyOtp("tx-1", "000000");

        assertEquals(TransactionStatus.FLAGGED, response.getStatus());
        verify(accounts).creditBalance(ALICE, new BigDecimal("500.00"), "refund:tx-1", "debit:tx-1");
        verify(events).publish(eq("fraud.detected"), eq("tx-1"), any());
        verify(events).publish(eq("transaction.refunded"), eq("tx-1"), any());
    }

    @Test
    void expiredOtpRefundsExactlyOnce() {
        Transaction t = txIn(TransactionStatus.PENDING_VERIFICATION);
        when(valueOps.get("verification.otp:tx-1")).thenReturn(null);

        TransactionResponse first = service.verifyOtp("tx-1", "123456");
        assertEquals(TransactionStatus.FAILED, first.getStatus());

        // A second call must not refund again: the state guard rejects it.
        assertThrows(InvalidTransactionStateException.class, () -> service.verifyOtp("tx-1", "123456"));
        verify(accounts, org.mockito.Mockito.times(1)).creditBalance(anyString(), any(), anyString(), anyString());
    }

    @Test
    void otpVerificationRejectedUnlessAwaitingVerification() {
        txIn(TransactionStatus.COMPLETED);
        assertThrows(InvalidTransactionStateException.class, () -> service.verifyOtp("tx-1", "123456"));
    }

    // ---------------------------------------------------------------- sweeper

    @Test
    void staleProcessingTransactionIsRefundedAndFailed() {
        Transaction t = txIn(TransactionStatus.PROCESSING);

        service.expireStale("tx-1", "timed out");

        assertEquals(TransactionStatus.FAILED, t.getStatus());
        verify(accounts).creditBalance(ALICE, new BigDecimal("500.00"), "refund:tx-1", "debit:tx-1");
    }

    @Test
    void sweeperIgnoresAlreadyFinishedTransactions() {
        txIn(TransactionStatus.COMPLETED);
        service.expireStale("tx-1", "timed out");
        verify(accounts, never()).creditBalance(anyString(), any(), anyString(), any());
    }

    @Test
    void generatedOtpsAreSixDigits() {
        for (int i = 0; i < 200; i++) {
            assertTrue(TransactionService.generateOtp().matches("\\d{6}"));
        }
    }
}
