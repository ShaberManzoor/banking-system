#!/usr/bin/env bash
# Executed/sourced by the official MySQL entrypoint only on a fresh volume.
# Subshell avoids modifying shell options in the parent entrypoint.
(
  set -euo pipefail
  export MYSQL_PWD="$MYSQL_ROOT_PASSWORD"
  # Fixed identifiers and validated passwords avoid SQL injection in this script.
  for service in account payment transaction fraud notification; do
    key="${service^^}_DB_PASSWORD"
    password="${!key}"
    if [[ ! "$password" =~ ^[A-Za-z0-9]{16,}$ ]]; then
      echo "Invalid $key: use at least 16 letters/digits." >&2
      exit 1
    fi
  done
  for service in account payment transaction fraud notification; do
    key="${service^^}_DB_PASSWORD"
    password="${!key}"
    mysql --protocol=socket -u root <<SQL
CREATE DATABASE IF NOT EXISTS \`${service}_db\` CHARACTER SET utf8mb4;
CREATE USER IF NOT EXISTS '${service}_user'@'%' IDENTIFIED BY '${password}';
GRANT ALL PRIVILEGES ON \`${service}_db\`.* TO '${service}_user'@'%';
SQL
  done
)
