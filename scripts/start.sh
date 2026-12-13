#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
command -v docker >/dev/null || { echo 'Install Docker Desktop or Docker Engine + Compose v2.' >&2; exit 1; }
docker compose version >/dev/null
docker info >/dev/null 2>&1 || { echo 'Start Docker Desktop / Docker daemon first.' >&2; exit 1; }
bash scripts/init-local-env.sh
docker compose config --quiet
# Keep the existing database and Kafka volumes. Do not automatically delete data.
docker compose up --build -d --wait --wait-timeout 300
docker compose ps
printf '\nBanking stack started. Gateway health: see published port in docker compose ps.\n'
