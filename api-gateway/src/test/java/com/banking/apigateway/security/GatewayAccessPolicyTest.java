package com.banking.apigateway.security;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import com.banking.apigateway.security.GatewayAccessPolicy.Access;

class GatewayAccessPolicyTest {

    private final GatewayAccessPolicy policy = new GatewayAccessPolicy();

    @Test
    void healthAndWebhookArePublic() {
        assertEquals(Access.PUBLIC, policy.classify("GET", "/actuator/health"));
        assertEquals(Access.PUBLIC, policy.classify("POST", "/api/v1/payments/webhook"));
    }

    @Test
    void webhookIsOnlyPublicForPost() {
        assertEquals(Access.AUTHENTICATED, policy.classify("GET", "/api/v1/payments/webhook"));
    }

    @Test
    void moneyMovingAccountEndpointsAreNeverExposed() {
        assertEquals(Access.INTERNAL_ONLY, policy.classify("PUT", "/api/v1/accounts/123456789012/deduct"));
        assertEquals(Access.INTERNAL_ONLY, policy.classify("PUT", "/api/v1/accounts/123456789012/credit"));
    }

    @Test
    void blockRequiresAdmin() {
        assertEquals(Access.ADMIN, policy.classify("PUT", "/api/v1/accounts/123456789012/block"));
    }

    @Test
    void everythingElseNeedsAuthentication() {
        assertEquals(Access.AUTHENTICATED, policy.classify("POST", "/api/v1/transactions/transfer"));
        assertEquals(Access.AUTHENTICATED, policy.classify("GET", "/api/v1/accounts/123456789012/balance"));
    }

    @Test
    void nonCanonicalPathsAreRejectedSoTheyCannotBypassTheInternalRules() {
        assertEquals(Access.REJECT, policy.classify("PUT", "/api/v1/accounts/../accounts/1/credit"));
        assertEquals(Access.REJECT, policy.classify("PUT", "/api/v1/accounts/1/./credit"));
        assertEquals(Access.REJECT, policy.classify("PUT", "/api/v1/accounts//1/credit"));
        assertEquals(Access.REJECT, policy.classify("PUT", "/api/v1/accounts/1/credit;x=y"));
        assertEquals(Access.REJECT, policy.classify("PUT", "/api/v1/accounts/1%2Fcredit"));
        assertEquals(Access.REJECT, policy.classify("GET", "/api/v1/accounts/.."));
    }
}
