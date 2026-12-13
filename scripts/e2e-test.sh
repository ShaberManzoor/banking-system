#!/usr/bin/env bash
# End-to-end test of the transfer saga against a running stack (docker compose up -d --wait).
# Covers: auth, internal-endpoint lockdown, happy path, receiver credit, OTP flow with lockout, idempotent refunds.
set -euo pipefail
cd "$(dirname "$0")/.."

GW="${GATEWAY_URL:-http://localhost:${GATEWAY_PORT:-8080}}"
TOKEN="$(bash scripts/dev-token.sh e2e-user USER)"
ADMIN="$(bash scripts/dev-token.sh e2e-admin USER,ADMIN)"
auth=(-H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json')
fail() { echo "FAIL: $*" >&2; exit 1; }
pass() { echo "PASS  $*"; }
field() { python3 -c "import sys,json; print(json.load(sys.stdin)['$1'])"; }
code()  { curl -s -o /dev/null -w '%{http_code}' "$@"; }
wait_status() { # id wanted-status [timeout-seconds]
  for _ in $(seq 1 "${3:-30}"); do
    s="$(curl -s "${auth[@]}" "$GW/api/v1/transactions/$1" | field status)"
    [[ "$s" == "$2" ]] && return 0; sleep 1
  done; fail "transaction $1 did not reach $2 (last: $s)"
}
balance() { curl -s "${auth[@]}" "$GW/api/v1/accounts/$1/balance"; }
new_account() { # name deposit
  curl -s "${auth[@]}" -X POST "$GW/api/v1/accounts" -d "{\"accountHolderName\":\"$1\",\"email\":\"$1.$RANDOM$RANDOM@example.com\",\"phone\":\"9000000000\",\"accountType\":\"SAVINGS\",\"initialDeposit\":$2}" | field accountNumber
}

# --- security -------------------------------------------------------------------------------------------
[[ "$(code "$GW/api/v1/accounts/123456789012")" == 401 ]] && pass "no token -> 401" || fail "unauthenticated call was not rejected"
[[ "$(code -H 'Authorization: Bearer garbage' "$GW/api/v1/accounts/123456789012")" == 401 ]] && pass "bad token -> 401" || fail "bad token accepted"

A="$(new_account alice 50000)"; B="$(new_account bob 1000)"; pass "accounts created ($A, $B)"
[[ "$(code "${auth[@]}" -X PUT "$GW/api/v1/accounts/$A/credit?amount=999999")" == 403 ]] && pass "internal /credit blocked at the gateway" || fail "money-minting endpoint is exposed!"
[[ "$(code "${auth[@]}" -X PUT "$GW/api/v1/accounts/$B/block")" == 403 ]] && pass "block requires ADMIN" || fail "non-admin could block an account"

# --- validation -----------------------------------------------------------------------------------------
[[ "$(code "${auth[@]}" -X POST "$GW/api/v1/transactions/transfer" -d "{\"senderAccountNumber\":\"$A\",\"receiverAccountNumber\":\"$A\",\"amount\":10}")" == 400 ]] && pass "self-transfer rejected" || fail "self-transfer allowed"

# --- happy path -----------------------------------------------------------------------------------------
T="$(curl -s "${auth[@]}" -X POST "$GW/api/v1/transactions/transfer" -d "{\"senderAccountNumber\":\"$A\",\"receiverAccountNumber\":\"$B\",\"amount\":500,\"description\":\"rent\"}" | field id)"
wait_status "$T" COMPLETED
sleep 2
[[ "$(balance "$A")" == "49500.00" ]] && pass "sender debited exactly once" || fail "sender balance $(balance "$A")"
[[ "$(balance "$B")" == "1500.00" ]] && pass "receiver credited exactly once" || fail "receiver balance $(balance "$B")"

# --- fraud + OTP lockout --------------------------------------------------------------------------------
# 45,000 of 49,500 is > 90 % of the pre-transfer balance -> flagged for OTP.
T2="$(curl -s "${auth[@]}" -X POST "$GW/api/v1/transactions/transfer" -d "{\"senderAccountNumber\":\"$A\",\"receiverAccountNumber\":\"$B\",\"amount\":45000}" | field id)"
wait_status "$T2" PENDING_VERIFICATION
for n in 1 2; do
  [[ "$(code "${auth[@]}" -X POST "$GW/api/v1/transactions/$T2/verify" -d '{"otp":"000000"}')" == 401 ]] && pass "wrong OTP #$n -> 401" || fail "wrong OTP not rejected"
done
curl -s "${auth[@]}" -X POST "$GW/api/v1/transactions/$T2/verify" -d '{"otp":"000000"}' | field status | grep -q FLAGGED && pass "3rd wrong OTP -> FLAGGED + refunded" || fail "lockout did not trigger"
sleep 2
[[ "$(balance "$A")" == "49500.00" ]] && pass "sender refunded exactly once" || fail "sender balance after refund $(balance "$A")"
[[ "$(code "${auth[@]}" -X POST "$GW/api/v1/transactions/$T2/verify" -d '{"otp":"000000"}')" == 409 ]] && pass "closed transaction cannot be re-verified (no double refund)" || fail "re-verify allowed"
curl -s "${auth[@]}" "$GW/api/v1/accounts/$A" | field status | grep -q BLOCKED && pass "account blocked after fraud" || fail "account not blocked"

echo; echo "All end-to-end checks passed."
