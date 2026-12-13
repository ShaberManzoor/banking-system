package com.banking.paymentservice.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.Optional;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import com.banking.paymentservice.dto.CreatePaymentRequest;
import com.banking.paymentservice.entity.Payment;
import com.banking.paymentservice.entity.PaymentStatus;
import com.banking.paymentservice.exception.PaymentException;
import com.banking.paymentservice.repository.PaymentRepository;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PaymentServiceTest {

    private static final String SECRET = "whsec_test_secret";

    @Mock PaymentRepository repository;
    @Mock EventPublisher events;

    private PaymentService service;
    private Payment payment;

    @BeforeEach
    void setUp() {
        service = new PaymentService(repository, events, "rzp_test_x", "secret", SECRET);
        payment = new Payment();
        payment.setId("pay-1");
        payment.setRazorpayOrderId("order_1");
        payment.setAccountNumber("111111111111");
        payment.setAmount(new BigDecimal("500.00"));
        payment.setStatus(PaymentStatus.CREATED);
        when(repository.findByRazorpayOrderId("order_1")).thenReturn(Optional.of(payment));
    }

    private static String sign(String body, String secret) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
    }

    private static String webhook(String event, long paise) {
        return "{\"event\":\"" + event + "\",\"payload\":{\"payment\":{\"entity\":"
                + "{\"id\":\"pay_rzp_1\",\"order_id\":\"order_1\",\"amount\":" + paise + "}}}}";
    }

    // ----------------------------------------------------------------- signature

    @Test
    void signatureVerifierAcceptsOnlyTheCorrectHmac() throws Exception {
        String body = "{\"a\":1}";
        assertTrue(WebhookSignatureVerifier.isValid(body, sign(body, SECRET), SECRET));
        assertFalse(WebhookSignatureVerifier.isValid(body, sign(body, "other"), SECRET));
        assertFalse(WebhookSignatureVerifier.isValid(body + " ", sign(body, SECRET), SECRET));
        assertFalse(WebhookSignatureVerifier.isValid(body, null, SECRET));
        assertFalse(WebhookSignatureVerifier.isValid(body, sign(body, SECRET), ""));
    }

    @Test
    void webhookWithBadSignatureIsRejectedAndChangesNothing() {
        PaymentException e = assertThrows(PaymentException.class,
                () -> service.handleWebhook(webhook("payment.captured", 50000), "deadbeef"));
        assertEquals(400, e.getStatus().value());
        verify(repository, never()).save(any());
        verify(events, never()).publish(anyString(), anyString(), any());
    }

    @Test
    void webhookFailsClosedWhenSecretNotConfigured() {
        PaymentService unconfigured = new PaymentService(repository, events, "k", "s", "");
        String body = webhook("payment.captured", 50000);
        PaymentException e = assertThrows(PaymentException.class,
                () -> unconfigured.handleWebhook(body, "anything"));
        assertEquals(503, e.getStatus().value());
    }

    // ----------------------------------------------------------------- captured

    @Test
    void capturedWebhookCompletesPaymentAndPublishesEvent() throws Exception {
        String body = webhook("payment.captured", 50000);

        service.handleWebhook(body, sign(body, SECRET));

        assertEquals(PaymentStatus.COMPLETED, payment.getStatus());
        assertEquals("pay_rzp_1", payment.getRazorpayPaymentId());
        verify(events).publish(eq("payment.completed"), eq("pay-1"), any());
    }

    @Test
    void duplicateWebhookIsIdempotent() throws Exception {
        payment.setStatus(PaymentStatus.COMPLETED);
        String body = webhook("payment.captured", 50000);

        service.handleWebhook(body, sign(body, SECRET));

        verify(repository, never()).save(any());
        verify(events, never()).publish(anyString(), anyString(), any());
    }

    @Test
    void amountMismatchIsNeverCompleted() throws Exception {
        String body = webhook("payment.captured", 100); // provider says Rs 1, we asked for Rs 500

        service.handleWebhook(body, sign(body, SECRET));

        assertEquals(PaymentStatus.CREATED, payment.getStatus());
        verify(events, never()).publish(anyString(), anyString(), any());
    }

    @Test
    void unknownOrderIsIgnored() throws Exception {
        when(repository.findByRazorpayOrderId("order_1")).thenReturn(Optional.empty());
        String body = webhook("payment.captured", 50000);

        service.handleWebhook(body, sign(body, SECRET));

        verify(events, never()).publish(anyString(), anyString(), any());
    }

    // ----------------------------------------------------------------- failed

    @Test
    void failedWebhookMarksPaymentFailed() throws Exception {
        String body = webhook("payment.failed", 50000);

        service.handleWebhook(body, sign(body, SECRET));

        assertEquals(PaymentStatus.FAILED, payment.getStatus());
        verify(events).publish(eq("payment.failed"), eq("pay-1"), any());
    }

    @Test
    void failedWebhookCannotOverwriteACompletedPayment() throws Exception {
        payment.setStatus(PaymentStatus.COMPLETED);
        String body = webhook("payment.failed", 50000);

        service.handleWebhook(body, sign(body, SECRET));

        assertEquals(PaymentStatus.COMPLETED, payment.getStatus());
    }

    @Test
    void unrelatedEventsAreIgnored() throws Exception {
        String body = webhook("order.paid", 50000);
        service.handleWebhook(body, sign(body, SECRET));
        verify(events, never()).publish(anyString(), anyString(), any());
    }

    // ----------------------------------------------------------------- order creation

    @Test
    void orderCreationRequiresProviderKeys() {
        PaymentService noKeys = new PaymentService(repository, events, "", "", SECRET);
        CreatePaymentRequest req = new CreatePaymentRequest("111111111111", BigDecimal.TEN, "x");
        PaymentException e = assertThrows(PaymentException.class, () -> noKeys.createPaymentOrder(req));
        assertEquals(503, e.getStatus().value());
    }

    @Test
    void paiseConversionIsExactAndRejectsFractions() {
        assertEquals(50000L, PaymentService.toPaise(new BigDecimal("500.00")));
        assertEquals(1L, PaymentService.toPaise(new BigDecimal("0.01")));
        assertThrows(PaymentException.class, () -> PaymentService.toPaise(new BigDecimal("1.005")));
    }
}
