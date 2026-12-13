# Local development infrastructure

Start all six applications and MySQL, Redis and Kafka with `bash scripts/start.sh`.
For infrastructure-only development (applications running in IntelliJ):

```sh
bash scripts/init-local-env.sh
docker compose up -d --wait mysql redis kafka
```

Run `bash scripts/smoke-test.sh` for infrastructure checks, and `bash scripts/app-smoke-test.sh` after starting all apps. See the root README for ports, configuration, and limitations.
