package com.banking.notificationservice.service;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

class NotificationServiceTest {

    private final NotificationService service = new NotificationService(true);

    @Test
    void maskKeepsOnlyLastFourDigits() {
        assertEquals("********1234", NotificationService.mask("123456781234", 4));
        assertEquals("123", NotificationService.mask("123", 4));
    }

    @Test
    void numericAmountsDoNotCauseClassCastExceptions() {
        // JSON numbers arrive as Integer/Double, not String - this crashed the old (String) cast.
        Map<String, Object> payload = new HashMap<>();
        payload.put("accountNumber", "123456781234");
        payload.put("amount", 500.5);
        payload.put("razorpayPaymentId", "pay_123");
        assertDoesNotThrow(() -> service.consumePaymentCompleted(payload));
        payload.put("amount", 500);
        assertDoesNotThrow(() -> service.consumePaymentFailed(payload));
    }

    @Test
    void missingRequiredFieldIsRejectedSoItReachesTheDeadLetterTopic() {
        Map<String, Object> payload = new HashMap<>();
        payload.put("accountNumber", "123456781234");
        assertThrows(IllegalArgumentException.class, () -> service.consumePaymentFailed(payload));
    }

    @Test
    void otpAlertWorksInDemoAndMaskedMode() {
        Map<String, Object> payload = new HashMap<>();
        payload.put("accountNumber", "123456781234");
        payload.put("otp", "654321");
        payload.put("amount", 1000);
        payload.put("reason", "velocity");
        assertDoesNotThrow(() -> service.consumeGeneratedOtp(payload));
        assertDoesNotThrow(() -> new NotificationService(false).consumeGeneratedOtp(payload));
    }
}
