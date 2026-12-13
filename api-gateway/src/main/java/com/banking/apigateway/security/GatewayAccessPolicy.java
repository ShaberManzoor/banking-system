package com.banking.apigateway.security;

import java.util.regex.Pattern;

/**
 * Decides what kind of caller a request needs. Kept free of Spring types so it is trivial to unit test.
 */
public class GatewayAccessPolicy {

    public enum Access {
        /** No token needed (health probes, signature-protected webhooks). */
        PUBLIC,
        /** Service-to-service endpoints; never reachable through the public gateway. */
        INTERNAL_ONLY,
        /** Valid token carrying the admin role. */
        ADMIN,
        /** Non-canonical path (dot segments, double slashes, matrix params): rejected outright. */
        REJECT,
        /** Any valid token. */
        AUTHENTICATED
    }

    private static final Pattern INTERNAL_ACCOUNT_OPS =
            Pattern.compile("^/api/v1/accounts/[^/]+/(deduct|credit)/?$");
    private static final Pattern ADMIN_ACCOUNT_OPS =
            Pattern.compile("^/api/v1/accounts/[^/]+/block/?$");

    public Access classify(String method, String path) {
        // Path-based rules are only trustworthy if the path is already canonical. Otherwise something like
        // "/api/v1/accounts/../accounts/1/credit" could slip past the INTERNAL_ONLY check and be normalised
        // later by a downstream server. Refuse anything that is not already in canonical form.
        if (!isCanonical(path)) {
            return Access.REJECT;
        }
        if (path.equals("/actuator/health") || path.startsWith("/actuator/health/")) {
            return Access.PUBLIC;
        }
        // The Razorpay webhook cannot carry our JWT; payment-service verifies Razorpay's HMAC signature instead.
        if ("POST".equalsIgnoreCase(method) && path.equals("/api/v1/payments/webhook")) {
            return Access.PUBLIC;
        }
        if (INTERNAL_ACCOUNT_OPS.matcher(path).matches()) {
            return Access.INTERNAL_ONLY;
        }
        if (ADMIN_ACCOUNT_OPS.matcher(path).matches()) {
            return Access.ADMIN;
        }
        return Access.AUTHENTICATED;
    }

    private static boolean isCanonical(String path) {
        return path != null
                && path.startsWith("/")
                && !path.contains("//")
                && !path.contains("\\")
                && !path.contains(";")
                && !path.contains("%")
                && !path.contains("/./")
                && !path.contains("/../")
                && !path.endsWith("/.")
                && !path.endsWith("/..");
    }
}
