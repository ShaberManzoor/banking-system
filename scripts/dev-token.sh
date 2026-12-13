#!/usr/bin/env bash
# Mints a short-lived HS256 JWT for local testing (there is no login service yet; see the README roadmap).
# Usage: bash scripts/dev-token.sh [subject] [roles-comma-separated]
#   bash scripts/dev-token.sh alice USER
#   bash scripts/dev-token.sh admin USER,ADMIN
set -euo pipefail
cd "$(dirname "$0")/.."
SUBJECT="${1:-demo-user}"
ROLES="${2:-USER}"
SECRET="$(grep '^JWT_SECRET=' .env | cut -d= -f2-)"
ISSUER="$(grep '^JWT_ISSUER=' .env | cut -d= -f2- || true)"; ISSUER="${ISSUER:-banking-system}"
[[ -n "$SECRET" ]] || { echo 'JWT_SECRET missing from .env; run scripts/init-local-env.sh' >&2; exit 1; }

b64url() { openssl base64 -A | tr '+/' '-_' | tr -d '='; }
roles_json="$(printf '"%s"' "${ROLES//,/\",\"}")"
now="$(date +%s)"; exp=$((now + 3600))
header="$(printf '{"alg":"HS256","typ":"JWT"}' | b64url)"
payload="$(printf '{"sub":"%s","iss":"%s","roles":[%s],"iat":%s,"exp":%s}' "$SUBJECT" "$ISSUER" "$roles_json" "$now" "$exp" | b64url)"
signature="$(printf '%s.%s' "$header" "$payload" | openssl dgst -binary -sha256 -hmac "$SECRET" | b64url)"
printf '%s.%s.%s\n' "$header" "$payload" "$signature"
