#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
# Verify each service account can connect only to its intended database.
docker compose exec -T mysql bash -euc '
  for service in account payment transaction fraud notification; do
    key="${service^^}_DB_PASSWORD"
    export MYSQL_PWD="${!key}"
    mysql --protocol=TCP -h 127.0.0.1 -u "${service}_user" "${service}_db" -Nse "SELECT 1" | grep -qx 1
    if [[ "$service" != account ]] && mysql --protocol=TCP -h 127.0.0.1 -u "${service}_user" account_db -Nse "SELECT 1" >/dev/null 2>&1; then
      echo "Unexpected cross-database access for $service" >&2; exit 1
    fi
  done
  export MYSQL_PWD="$ACCOUNT_DB_PASSWORD"
  if mysql --protocol=TCP -h 127.0.0.1 -u account_user payment_db -Nse "SELECT 1" >/dev/null 2>&1; then
    echo "Unexpected cross-database access for account" >&2; exit 1
  fi
'
docker compose exec -T redis sh -ec 'REDISCLI_AUTH="$REDIS_PASSWORD" redis-cli ping | grep -qx PONG; redis-cli ping | grep -q NOAUTH'
# Create a unique test topic, publish and consume one event, then clean up.
topic="infra-smoke-$(date +%s)-$$"
kafka_cli() { docker compose exec -T -e KAFKA_HEAP_OPTS='-Xms64m -Xmx128m' kafka "/opt/kafka/bin/$1.sh" "${@:2}"; }
cleanup() { kafka_cli kafka-topics --bootstrap-server kafka:29092 --delete --topic "$topic" >/dev/null 2>&1 || true; }
trap cleanup EXIT
kafka_cli kafka-topics --bootstrap-server kafka:29092 --create --topic "$topic" --partitions 1 --replication-factor 1
printf 'banking-infra-ok\n' | kafka_cli kafka-console-producer --bootstrap-server kafka:29092 --topic "$topic"
kafka_cli kafka-console-consumer --bootstrap-server kafka:29092 --topic "$topic" --from-beginning --max-messages 1 --timeout-ms 15000 | grep -qx banking-infra-ok
printf 'MySQL, Redis and Kafka smoke tests passed.\n'
