package com.banking.fraudservice.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.Map;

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
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import com.banking.fraudservice.client.AccountServiceClient;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class FraudDetectionServiceTest {

    private static final String ACC = "111111111111";

    @Mock AccountServiceClient accountClient;
    @Mock KafkaTemplate<String, Object> kafka;
    @Mock RedisTemplate<String, String> redis;
    @Mock ValueOperations<String, String> valueOps;

    private FraudDetectionService service;

    @BeforeEach
    void setUp() {
        when(redis.opsForValue()).thenReturn(valueOps);
        when(valueOps.increment(anyString())).thenReturn(1L);
        service = new FraudDetectionService(accountClient, kafka, redis);
        ReflectionTestUtils.setField(service, "maxTransPerMin", 5);
        ReflectionTestUtils.setField(service, "suspiciousMultiplier", 3.0);
        ReflectionTestUtils.setField(service, "maxBalancePercentage", 0.90);
    }

    private Map<String, Object> payload(String amount) {
        return Map.of("transactionId", "tx-1", "senderAccountNumber", ACC, "amount", amount);
    }

    /** The saga debits first, so the account service reports the balance AFTER the transfer. */
    private void balanceAfterDebit(String balance) {
        when(accountClient.getBalance(ACC)).thenReturn(new BigDecimal(balance));
    }

    @Test
    void ordinaryTransferIsClean() {
        balanceAfterDebit("49500");               // 50,000 before a 500 transfer
        service.checkTransaction(payload("500"));
        verify(kafka).send(eq("fraud.check.clean"), eq("tx-1"), any());
        verify(kafka, never()).send(eq("verification.required"), anyString(), any());
    }

    @Test
    void movingTheWholeBalanceIsFlagged() {
        balanceAfterDebit("0");                   // 100% of a 1,000 balance: the original code skipped this case
        service.checkTransaction(payload("1000"));
        verify(kafka).send(eq("verification.required"), eq("tx-1"), any());
    }

    @Test
    void transferAboveNinetyPercentOfPreTransferBalanceIsFlagged() {
        balanceAfterDebit("99");                  // 1,000 before, 901 moved => 90.1 %
        service.checkTransaction(payload("901"));
        verify(kafka).send(eq("verification.required"), eq("tx-1"), any());
    }

    @Test
    void transferBelowThresholdIsNotFlaggedByBalanceRule() {
        balanceAfterDebit("100");                 // 1,000 before, 900 moved => exactly 90 %
        service.checkTransaction(payload("900"));
        verify(kafka).send(eq("fraud.check.clean"), eq("tx-1"), any());
    }

    @Test
    void velocityLimitFlagsTheSixthTransferInAMinute() {
        balanceAfterDebit("49500");
        when(valueOps.increment("fraud:velocity:" + ACC)).thenReturn(6L);
        service.checkTransaction(payload("500"));
        verify(kafka).send(eq("verification.required"), eq("tx-1"), any());
    }

    @Test
    void firstTransferSetsTheBaselineAverage() {
        balanceAfterDebit("49500");
        when(valueOps.get("fraud:avg_amount:" + ACC)).thenReturn(null);
        service.checkTransaction(payload("500"));
        verify(valueOps).set("fraud:avg_amount:" + ACC, "500");
    }

    @Test
    void amountFarAboveAverageIsFlaggedAndDoesNotPoisonTheBaseline() {
        balanceAfterDebit("40000");
        when(valueOps.get("fraud:avg_amount:" + ACC)).thenReturn("100.00");

        service.checkTransaction(payload("301"));  // > 3 x 100

        verify(kafka).send(eq("verification.required"), eq("tx-1"), any());
        verify(valueOps, never()).set(eq("fraud:avg_amount:" + ACC), anyString());
    }

    @Test
    void normalAmountUpdatesRunningAverage() {
        balanceAfterDebit("40000");
        when(valueOps.get("fraud:avg_amount:" + ACC)).thenReturn("100.00");

        service.checkTransaction(payload("200"));

        ArgumentCaptor<String> avg = ArgumentCaptor.forClass(String.class);
        verify(valueOps).set(eq("fraud:avg_amount:" + ACC), avg.capture());
        assertEquals(new BigDecimal("150.00"), new BigDecimal(avg.getValue()));
    }
}
