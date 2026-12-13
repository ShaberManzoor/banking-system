package com.banking.notificationservice.service;

import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.stereotype.Service;

import lombok.extern.slf4j.Slf4j;

/**
 * Turns domain events into customer alerts. Delivery is a log line for now; replace {@link #sendAlert} with an
 * email/SMS/push provider. Errors propagate to the Kafka error handler (retry, then dead-letter topic).
 */
@Service
@Slf4j
public class NotificationService {

    private final boolean demoMode;

    public NotificationService(@Value("${notification.demo-mode:true}") boolean demoMode) {
        this.demoMode = demoMode;
    }

    @KafkaListener(topics = "transaction.otp.generated")
    public void consumeGeneratedOtp(@Payload Map<String, Object> payload) {
        String otp = text(payload, "otp");
        sendAlert(text(payload, "accountNumber"), "TRANSACTION VERIFICATION REQUIRED",
                String.format(
                        "Reason: %s. A transaction of %s is pending verification. Your OTP is %s. "
                                + "It expires in a few minutes. If this wasn't you, do not share this code.",
                        text(payload, "reason"), text(payload, "amount"), demoMode ? otp : mask(otp)));
    }

    @KafkaListener(topics = "transaction.completed")
    public void consumeTransactionCompleted(@Payload Map<String, Object> payload) {
        String amount = text(payload, "amount");
        String sender = text(payload, "senderAccountNumber");
        String receiver = text(payload, "receiverAccountNumber");
        sendAlert(sender, "DEBIT ALERT", String.format("%s debited from account %s", amount, mask(sender, 4)));
        sendAlert(receiver, "CREDIT ALERT", String.format("%s credited to account %s", amount, mask(receiver, 4)));
    }

    @KafkaListener(topics = "fraud.detected")
    public void consumeFraudDetected(@Payload Map<String, Object> payload) {
        String account = text(payload, "accountNumber");
        sendAlert(account, "SUSPICIOUS ACTIVITY DETECTED", String.format(
                "Your account %s has been blocked. Reason: %s. Please contact your bank immediately.",
                mask(account, 4), text(payload, "reason")));
    }

    @KafkaListener(topics = "transaction.refunded")
    public void consumeTransactionRefunded(@Payload Map<String, Object> payload) {
        String account = text(payload, "senderAccountNumber");
        String amount = text(payload, "amount");
        sendAlert(account, "REFUND PROCESSED", String.format(
                "Your transaction of %s was cancelled. Reason: %s. %s has been refunded to account %s.",
                amount, text(payload, "reason"), amount, mask(account, 4)));
    }

    @KafkaListener(topics = "payment.completed")
    public void consumePaymentCompleted(@Payload Map<String, Object> payload) {
        sendAlert(text(payload, "accountNumber"), "PAYMENT SUCCESSFUL", String.format(
                "Payment of %s is completed. Razorpay payment id: %s",
                text(payload, "amount"), text(payload, "razorpayPaymentId")));
    }

    @KafkaListener(topics = "payment.failed")
    public void consumePaymentFailed(@Payload Map<String, Object> payload) {
        sendAlert(text(payload, "accountNumber"), "PAYMENT FAILED", String.format(
                "Payment of %s failed. Please try again or contact support.", text(payload, "amount")));
    }

    private void sendAlert(String accountNumber, String subject, String message) {
        log.info("ALERT to account {} | {} | {}", mask(accountNumber, 4), subject, message);
    }

    /** Values from JSON may be Strings, Integers or Doubles; never cast, always stringify. */
    static String text(Map<String, Object> payload, String field) {
        Object value = payload.get(field);
        if (value == null) {
            throw new IllegalArgumentException("Event is missing required field: " + field);
        }
        return String.valueOf(value);
    }

    static String mask(String value) {
        return "******";
    }

    /** Keeps the last {@code visible} characters, e.g. 12-digit account numbers become ********1234. */
    static String mask(String value, int visible) {
        if (value == null || value.length() <= visible) {
            return value;
        }
        return "*".repeat(value.length() - visible) + value.substring(value.length() - visible);
    }
}
