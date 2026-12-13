#!/usr/bin/env bash
# Quick diagnosis for "service can't connect to MySQL/Redis/Kafka". Usage: bash scripts/doctor.sh
cd "$(dirname "$0")/.."
ok()   { printf 'OK    %s\n' "$*"; }
bad()  { printf 'FIX   %s\n' "$*"; }

command -v docker >/dev/null && docker info >/dev/null 2>&1 && ok "Docker is running" || { bad "Docker is not running. Start Docker Desktop."; exit 1; }
[[ -f .env ]] && ok ".env exists" || { bad ".env missing -> run: bash scripts/init-local-env.sh"; exit 1; }

for key in ACCOUNT_DB_PASSWORD PAYMENT_DB_PASSWORD TRANSACTION_DB_PASSWORD FRAUD_DB_PASSWORD NOTIFICATION_DB_PASSWORD; do
  v="$(grep "^$key=" .env | cut -d= -f2-)"
  [[ "$v" =~ ^[A-Za-z0-9]{16,}$ ]] || bad "$key must be 16+ letters/digits only (MySQL init rejects hyphens/symbols). Easiest: rm .env && docker compose down -v && bash scripts/init-local-env.sh"
done

for svc in mysql redis kafka; do
  state="$(docker compose ps --format '{{.Service}} {{.Health}}' 2>/dev/null | awk -v s="$svc" '$1==s{print $2}')"
  [[ "$state" == "healthy" ]] && ok "$svc is healthy" || bad "$svc is '${state:-not running}' -> docker compose up -d --wait $svc ; docker compose logs --tail 40 $svc"
done

if docker compose exec -T mysql sh -c 'MYSQL_PWD="$ACCOUNT_DB_PASSWORD" mysql -h127.0.0.1 -uaccount_user account_db -Nse "select 1"' 2>/dev/null | grep -qx 1; then
  ok "account_user can log in to account_db with the password in .env"
else
  bad "account_user login failed. The database volume was created with different passwords. Reset: docker compose down -v && bash scripts/init-local-env.sh && docker compose up -d --wait mysql redis kafka"
fi
echo "Port check (host side): MYSQL_PORT=$(grep '^MYSQL_PORT=' .env | cut -d= -f2-)"
(echo > /dev/tcp/127.0.0.1/"$(grep '^MYSQL_PORT=' .env | cut -d= -f2- || echo 3306)") 2>/dev/null && ok "3306 reachable on 127.0.0.1" || bad "nothing is listening on the MySQL port on 127.0.0.1"
