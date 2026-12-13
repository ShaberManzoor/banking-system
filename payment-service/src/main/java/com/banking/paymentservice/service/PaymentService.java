package com.banking.paymentservice.service;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import org.json.JSONObject;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.banking.paymentservice.dto.CreatePaymentRequest;
import com.banking.paymentservice.dto.PaymentOrderResponse;
import com.banking.paymentservice.entity.Payment;
import com.banking.paymentservice.entity.PaymentStatus;
import com.banking.paymentservice.exception.PaymentException;
import com.banking.paymentservice.repository.PaymentRepository;
import com.razorpay.Order;
import com.razorpay.RazorpayClient;
import com.razorpay.RazorpayException;

import lombok.extern.slf4j.Slf4j;

@Service
@Slf4j
public class PaymentService {

    private static final String PAYMENT_COMPLETED_TOPIC = "payment.completed";
    private static final String PAYMENT_FAILED_TOPIC = "payment.failed";

    private final PaymentRepository paymentRepository;
    private final EventPublisher events;
    private final String keyId;
    private final String keySecret;
    private final String webhookSecret;

    public PaymentService(
            PaymentRepository paymentRepository,
            EventPublisher events,
            @Value("${razorpay.key-id}") String keyId,
            @Value("${razorpay.key-secret}") String keySecret,
            @Value("${razorpay.webhook-secret}") String webhookSecret) {
        this.paymentRepository = paymentRepository;
        this.events = events;
        this.keyId = keyId;
        this.keySecret = keySecret;
        this.webhookSecret = webhookSecret;
    }

    /**
     * Creates a Razorpay order and stores a CREATED payment. The browser then opens Razorpay Checkout; the final
     * outcome arrives later through the signed webhook, never from the client.
     */
    public PaymentOrderResponse createPaymentOrder(CreatePaymentRequest request) throws RazorpayException {
        if (isBlank(keyId) || isBlank(keySecret)) {
            throw new PaymentException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Payments are not configured (set RAZORPAY_KEY_ID and RAZORPAY_KEY_SECRET)");
        }
        long amountInPaise = toPaise(request.getAmount());

        JSONObject orderRequest = new JSONObject();
        orderRequest.put("amount", amountInPaise);
        orderRequest.put("currency", "INR");
        orderRequest.put("receipt", "rcpt_" + UUID.randomUUID().toString().replace("-", "").substring(0, 24));

        Order order = new RazorpayClient(keyId, keySecret).orders.create(orderRequest);
        String orderId = order.get("id").toString();

        Payment payment = new Payment();
        payment.setRazorpayOrderId(orderId);
        payment.setAccountNumber(request.getAccountNumber());
        payment.setCurrency("INR");
        payment.setAmount(request.getAmount());
        payment.setStatus(PaymentStatus.CREATED);
        payment.setDescription(request.getDescription());
        Payment saved = paymentRepository.save(payment);

        log.info("Payment order {} created for payment {}", orderId, saved.getId());
        return new PaymentOrderResponse(saved.getId(), orderId, request.getAmount(), "INR", "CREATED", keyId);
    }

    /**
     * Handles a Razorpay webhook. Fails closed: with no secret configured, or a bad signature, nothing is processed.
     * Duplicate deliveries are harmless because a payment that already reached a final state is left untouched.
     */
    @Transactional
    public void handleWebhook(String rawBody, String signature) {
        if (isBlank(webhookSecret)) {
            throw new PaymentException(HttpStatus.SERVICE_UNAVAILABLE, "Webhook secret is not configured");
        }
        if (!WebhookSignatureVerifier.isValid(rawBody, signature, webhookSecret)) {
            log.warn("Rejected webhook with invalid signature");
            throw new PaymentException(HttpStatus.BAD_REQUEST, "Invalid webhook signature");
        }

        JSONObject body = new JSONObject(rawBody);
        String event = body.optString("event", "");
        switch (event) {
            case "payment.captured" -> onCaptured(paymentEntity(body));
            case "payment.failed" -> onFailed(paymentEntity(body));
            default -> log.debug("Ignoring webhook event {}", event);
        }
    }

    private void onCaptured(JSONObject entity) {
        String orderId = entity.getString("order_id");
        String providerPaymentId = entity.getString("id");

        Payment payment = paymentRepository.findByRazorpayOrderId(orderId).orElse(null);
        if (payment == null) {
            log.warn("Webhook for unknown order {}", orderId);
            return;
        }
        if (isFinal(payment)) {
            log.info("Payment {} already {} - duplicate webhook ignored", payment.getId(), payment.getStatus());
            return;
        }
        if (entity.getLong("amount") != toPaise(payment.getAmount())) {
            // Never credit an amount we did not ask for.
            log.error("Amount mismatch for payment {}: expected {} paise, provider reported {}",
                    payment.getId(), toPaise(payment.getAmount()), entity.getLong("amount"));
            return;
        }

        payment.setRazorpayPaymentId(providerPaymentId);
        payment.setStatus(PaymentStatus.COMPLETED);
        paymentRepository.save(payment);

        Map<String, Object> out = new HashMap<>();
        out.put("paymentId", payment.getId());
        out.put("accountNumber", payment.getAccountNumber());
        out.put("amount", payment.getAmount());
        out.put("razorpayPaymentId", providerPaymentId);
        events.publish(PAYMENT_COMPLETED_TOPIC, payment.getId(), out);
        log.info("Payment {} completed", payment.getId());
    }

    private void onFailed(JSONObject entity) {
        String orderId = entity.getString("order_id");
        Payment payment = paymentRepository.findByRazorpayOrderId(orderId).orElse(null);
        if (payment == null) {
            log.warn("Webhook for unknown order {}", orderId);
            return;
        }
        if (isFinal(payment)) {
            log.info("Payment {} already {} - duplicate webhook ignored", payment.getId(), payment.getStatus());
            return;
        }

        payment.setStatus(PaymentStatus.FAILED);
        payment.setFailureReason("Payment failed via Razorpay");
        paymentRepository.save(payment);

        Map<String, Object> out = new HashMap<>();
        out.put("paymentId", payment.getId());
        out.put("accountNumber", payment.getAccountNumber());
        out.put("amount", payment.getAmount());
        out.put("reason", "Payment failed via Razorpay");
        events.publish(PAYMENT_FAILED_TOPIC, payment.getId(), out);
        log.warn("Payment {} failed", payment.getId());
    }

    /** Razorpay nests the order id inside payload.payment.entity, not at the top level. */
    private JSONObject paymentEntity(JSONObject body) {
        return body.getJSONObject("payload").getJSONObject("payment").getJSONObject("entity");
    }

    private boolean isFinal(Payment payment) {
        return payment.getStatus() == PaymentStatus.COMPLETED
                || payment.getStatus() == PaymentStatus.FAILED
                || payment.getStatus() == PaymentStatus.REFUNDED;
    }

    static long toPaise(BigDecimal rupees) {
        try {
            return rupees.movePointRight(2).longValueExact();
        } catch (ArithmeticException e) {
            throw new PaymentException(HttpStatus.BAD_REQUEST, "Amount supports at most 2 decimal places");
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
