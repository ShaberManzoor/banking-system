package com.banking.fraudservice.service;

import com.banking.fraudservice.client.AccountServiceClient;
import com.banking.fraudservice.model.FraudCheckResult;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

@Service
@Slf4j
@RequiredArgsConstructor
public class FraudDetectionService {

    private final AccountServiceClient accountServiceClient;
    private final KafkaTemplate<String, Object> kafkaTemplate;
    private final RedisTemplate<String, String> redisTemplate;

    @Value("${fraud.max-transactions-per-minute}")
    private int maxTransPerMin;

    @Value("${fraud.suspicious-amount-multiplier}")
    private double suspiciousMultiplier;

    @Value("${fraud.max-balance-percentage}")
    private double maxBalancePercentage;

    private static final String VERIFICATION_REQUIRED_TOPIC = "verification.required";
    private  static  final String FRAUD_CHECK_CLEAN_RESULT_TOPIC = "fraud.check.clean";

    public void checkTransaction(Map<String, Object> payload) {
        String transactionId = payload.get("transactionId").toString();
        String accountNumber = payload.get("senderAccountNumber").toString();
        BigDecimal amount = new BigDecimal(payload.get("amount").toString());

        // The transaction service debits the sender BEFORE publishing the event, so the balance we read here is
        // already net of this transfer. Add the amount back to get the balance the customer had when they asked.
        BigDecimal senderBalance = accountServiceClient.getBalance(accountNumber).add(amount);

        log.info("Checking transaction: {} account: {} amount: {} balance before transfer: {}",
                transactionId, accountNumber, amount, senderBalance);

        //Checking Fraud
        FraudCheckResult result = performFraudCheck(accountNumber, amount, senderBalance);

        if(result.isFraud()) {

            log.info("Suspicious activity detected - account: {} reason: {} -  Requesting OTP verificaiton",
            accountNumber, result.getReason());

            Map<String, Object> verificationEvent = new HashMap<>();
            verificationEvent.put("transactionId", transactionId);
            verificationEvent.put("accountNumber", accountNumber);
            verificationEvent.put("amount", amount);
            verificationEvent.put("reason", result.getReason());

            kafkaTemplate.send(VERIFICATION_REQUIRED_TOPIC, transactionId, verificationEvent);
        } else {
            // Clean Transaction
            log.info("Clean Transaction");

            Map<String, Object> transactionCleanEvent = new HashMap<>();
            transactionCleanEvent.put("transactionId", transactionId);
            transactionCleanEvent.put("isFraud", false);
            transactionCleanEvent.put("reason", null);

            kafkaTemplate.send(FRAUD_CHECK_CLEAN_RESULT_TOPIC, transactionId, transactionCleanEvent);
        }
    }

    private FraudCheckResult performFraudCheck(
            String accountNumber,
            BigDecimal amount,
            BigDecimal senderBalance
    ) {
        // Pattern 1: Velocity Check
        if(isVelocityExceeded(accountNumber)) {
            return new FraudCheckResult(true, "Too many transactions in a minute - velocity exceeded");
        }

        //Pattern 2: Suspicious Amount Check (far above the account's running average)
        if(isAmountSuspicious(accountNumber, amount)) {
            return new FraudCheckResult(true, "Unusual transaction amount - exceeds the configured multiple of your average");
        }

        //Pattern 3: Balance Check
        if(isBalanceCheckFailed(senderBalance, amount)) {
            return new FraudCheckResult(true, "Transaction exceeds the allowed share of the account balance");
        }

        return new FraudCheckResult(false, null);
    }

    private boolean isVelocityExceeded(String accountNumber) {
        String key = "fraud:velocity:" + accountNumber;
        Long count = redisTemplate.opsForValue().increment(key);

        if(count!=null && count==1) {
            redisTemplate.expire(key, Duration.ofSeconds(60));
        }

        log.info("Velocity check - account: {}, count: {} / {}", accountNumber, count, maxTransPerMin);

        return count!=null && count > maxTransPerMin;
    }

    private boolean isAmountSuspicious(String accountNumber, BigDecimal amount) {
        String avgKey = "fraud:avg_amount:" + accountNumber;
        String avgStr = redisTemplate.opsForValue().get(avgKey);

        if(avgStr==null) {
            redisTemplate.opsForValue().set(avgKey, amount.toString());
            return false;
        }

        BigDecimal avgAmount = new BigDecimal(avgStr);
        BigDecimal threshold = avgAmount.multiply(BigDecimal.valueOf(suspiciousMultiplier));
        boolean suspicious = amount.compareTo(threshold) > 0;

        // Only learn from normal behaviour: a suspicious amount must not raise the baseline for the next one.
        if (!suspicious) {
            BigDecimal newAvg = avgAmount.add(amount).divide(BigDecimal.valueOf(2), 2, RoundingMode.HALF_UP);
            redisTemplate.opsForValue().set(avgKey, newAvg.toString());
        }

        log.info("Amount check - amount: {}, threshold: {}, suspicious: {}", amount, threshold, suspicious);
        return suspicious;
    }

    private boolean isBalanceCheckFailed(BigDecimal senderBalance, BigDecimal amount) {
        BigDecimal maxAllowed = senderBalance.multiply(BigDecimal.valueOf(maxBalancePercentage));

        log.info("Balance check: amount: {}, maxAllowed: {}, suspicious: {}", amount, maxAllowed, amount.compareTo(maxAllowed)>0);

        return amount.compareTo(maxAllowed)>0;
    }
}
