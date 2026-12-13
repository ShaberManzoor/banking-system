#!/usr/bin/env bash
# Runs ONE service on your machine (not in Docker) against the Docker infrastructure.
# Usage: bash scripts/run-service.sh account-service
set -euo pipefail
cd "$(dirname "$0")/.."
SERVICE="${1:?Usage: bash scripts/run-service.sh <account-service|transaction-service|payment-service|fraud-service|notification-service|api-gateway>}"
[[ -d "$SERVICE" ]] || { echo "Unknown service: $SERVICE" >&2; exit 1; }
[[ -f .env ]] || bash scripts/init-local-env.sh

# Make sure the infrastructure the service needs is actually up (the usual cause of "Connection refused").
docker compose up -d --wait mysql redis kafka

# Export every variable from .env (DB passwords, REDIS_PASSWORD, JWT_SECRET, ...) into this process.
set -a; source .env; set +a

cd "$SERVICE"
chmod +x mvnw
exec ./mvnw spring-boot:run
