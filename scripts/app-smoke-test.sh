#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
# Test from each container, avoiding any need to publish internal app ports.
for pair in api-gateway:8080 account-service:8081 transaction-service:8082 payment-service:8083 fraud-service:8084 notification-service:8085; do
  service="${pair%:*}"; port="${pair#*:}"
  docker compose exec -T "$service" curl -fsS --max-time 5 "http://127.0.0.1:$port/actuator/health" | grep -Eq '"status"[[:space:]]*:[[:space:]]*"UP"'
  printf 'PASS %s health\n' "$service"
done
# Confirm the gateway's host binding also works, without assuming port 8080.
address="$(docker compose port api-gateway 8080)"
curl -fsS --max-time 5 "http://$address/actuator/health" | grep -Eq '"status"[[:space:]]*:[[:space:]]*"UP"'
printf 'PASS gateway host connectivity\n'
