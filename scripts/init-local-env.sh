#!/usr/bin/env bash
# Generates .env with unique random credentials. Never overwrites existing values; it only appends
# keys that are missing (so upgrading an old .env does not break existing database volumes).
set -euo pipefail
cd "$(dirname "$0")/.."
command -v openssl >/dev/null || { echo 'OpenSSL is required.' >&2; exit 1; }
umask 077

if [[ ! -e .env ]]; then
  {
    echo '# Generated local credentials. Do not commit.'
    for key in MYSQL_ROOT_PASSWORD ACCOUNT_DB_PASSWORD PAYMENT_DB_PASSWORD TRANSACTION_DB_PASSWORD FRAUD_DB_PASSWORD NOTIFICATION_DB_PASSWORD REDIS_PASSWORD; do
      printf '%s=%s\n' "$key" "$(openssl rand -hex 24)"
    done
    printf '\nMYSQL_PORT=3306\nREDIS_PORT=6379\nKAFKA_PORT=9092\nKAFKA_CLUSTER_ID=4L6g3nShT-eMCtK--X86sw\n'
  } > .env
  echo 'Created .env with unique local credentials.'
fi

append_if_missing() {
  local key="$1" value="$2"
  if ! grep -q "^${key}=" .env; then
    printf '%s=%s\n' "$key" "$value" >> .env
    echo "Added ${key} to .env"
  fi
}
append_if_missing JWT_SECRET "$(openssl rand -hex 32)"
append_if_missing JWT_ISSUER banking-system
append_if_missing NOTIFICATION_DEMO_MODE true
echo '.env is ready.'
