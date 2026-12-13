# Banking System: Event-Driven Microservices Platform

A distributed banking backend built with **Java 25, Spring Boot 4, Kafka, Redis, Docker and MySQL**. It models the core of a retail-banking system (accounts, money transfers, fraud screening, OTP step-up verification, third-party payments and notifications) as six independently deployable services.

The centrepiece is a **choreography-based Saga** for money transfers. Money is debited synchronously, the transfer is screened asynchronously by a fraud engine, and the outcome is either completion (credit receiver) or compensation (refund sender), with no distributed transaction or two-phase commit.

> **Scope:** This is a portfolio / learning project. Use synthetic data only. 

---

## Table of Contents

- [Highlights](#highlights)
- [Architecture](#architecture)
- [Transfer Saga](#transfer-saga)
- [Services](#services)
- [Kafka Topics](#kafka-topics)
- [Fraud Detection Rules](#fraud-detection-rules)
- [Tech Stack](#tech-stack)
- [Getting Started](#getting-started)
- [API Reference](#api-reference)
- [Example Walkthrough](#example-walkthrough)
- [Design Decisions](#design-decisions)
- [Project Structure](#project-structure)
- [Author](#author)

---

## Highlights

- **Saga pattern (choreography):** record intent, debit, fraud check, then complete or compensate, coordinated through Kafka events.
- **Money-safe by construction:** pessimistic row locking on balance changes, an idempotency ledger so retried calls and redelivered events never apply twice, and refunds that only reverse a debit that really happened.
- **Self-healing sagas:** a timeout sweeper refunds transfers that stall because a service was down or an event was lost.
- **Failure-aware messaging:** events are published only after the DB commit; consumers retry with back-off and then dead-letter to `<topic>.DLT` instead of swallowing errors.
- **Real-time fraud engine:** velocity, running-average anomaly and balance-ratio rules backed by Redis, configurable via properties.
- **Risk-based step-up authentication:** suspicious transfers pause for a `SecureRandom` OTP (Redis TTL, single use, 3 attempts); exhausting attempts refunds the sender and blocks the account.
- **Secured edge:** the gateway validates JWTs, requires an admin role for account blocking, never exposes the internal debit/credit endpoints, rejects non-canonical paths, and rate-limits per user or IP.
- **Webhook security:** Razorpay webhooks are authenticated with an HMAC-SHA256 signature check (constant-time), fail closed, and are idempotent.
- **Container-ready:** multi-stage non-root Dockerfiles for every service, health checks, resource limits, loopback-only ports.
- **Tested and automated:** JUnit/Mockito unit tests for the saga, OTP flow, fraud rules, idempotency, webhook handling and gateway security; a scripted end-to-end test; GitHub Actions CI with a secret scan.

---

## Architecture

```mermaid
flowchart LR
    Client([Client]) --> GW["API Gateway :8080<br/>JWT auth + rate limiting"]

    GW --> ACC["Account Service :8081"]
    GW --> TXN["Transaction Service :8082"]
    GW --> PAY["Payment Service :8083"]

    TXN -- "Feign (deduct / credit)" --> ACC
    FRD["Fraud Service :8084"] -- "Feign (balance)" --> ACC

    TXN <-. events .-> K[("Kafka")]
    FRD <-. events .-> K
    ACC <-. events .-> K
    PAY -. events .-> K
    K -.-> NOT["Notification Service :8085"]

    GW --- R[("Redis")]
    TXN --- R
    FRD --- R

    ACC --- M[("MySQL<br/>account_db")]
    TXN --- M2[("MySQL<br/>transaction_db")]
    PAY --- M3[("MySQL<br/>payment_db")]
```

**Communication style**

| Concern | Mechanism | Why |
|---|---|---|
| Needs an immediate answer (debit, balance lookup) | Synchronous REST via OpenFeign | The caller must know whether funds were available |
| State changes other services react to | Asynchronous Kafka events | Loose coupling, independent scaling and failure isolation |
| Short-lived security state (OTP, velocity counters) | Redis with TTL | Fast, self-expiring |

---

## Transfer Saga

```mermaid
sequenceDiagram
    autonumber
    participant C as Client
    participant T as Transaction Svc
    participant A as Account Svc
    participant K as Kafka
    participant F as Fraud Svc
    participant N as Notification Svc

    C->>T: POST /transactions/transfer
    T->>A: PUT /deduct (sync)
    T->>T: save PROCESSING
    T-)K: transaction.initiated
    T-->>C: 201 PROCESSING

    K-)F: transaction.initiated
    F->>A: GET /balance
    alt Clean
        F-)K: fraud.check.clean
        K-)T: fraud.check.clean
        T->>T: COMPLETED
        T-)K: transaction.completed
        K-)A: credit receiver
        K-)N: debit and credit alerts
    else Suspicious
        F-)K: verification.required
        K-)T: verification.required
        T->>T: PENDING_VERIFICATION, OTP in Redis (5 min TTL)
        T-)K: transaction.otp.generated
        K-)N: deliver OTP
        C->>T: POST /transactions/{id}/verify {otp}
        alt OTP correct
            T-)K: transaction.completed
        else OTP expired
            T->>A: PUT /credit (refund)
            T-)K: transaction.refunded
        else OTP wrong
            T-)K: fraud.detected (account blocked)
            T->>A: PUT /credit (refund)
            T-)K: transaction.refunded
        end
    end
```

**Transaction states:** `PENDING` (intent recorded) → `PROCESSING` (debited) → `PENDING_VERIFICATION` → `COMPLETED`, or `FAILED` (refunded: debit rejected, OTP expired, or saga timed out) / `FLAGGED` (refunded and account blocked after too many wrong OTPs).

**Failure handling**

| Failure | What happens |
|---|---|
| Debit rejected (insufficient funds, blocked account) | Transaction marked `FAILED`; nothing was debited |
| Service crashes mid-saga or an event is lost | `SagaTimeoutJob` refunds and fails the transfer after a configurable window |
| Kafka message redelivered | Idempotency keys (`debit:<id>`, `credit:<id>`, `refund:<id>`) make the repeat a no-op |
| Refund requested but debit state unknown | Refund carries `compensates=debit:<id>` and only applies if that debit exists |
| Poison message | Retried 3 times, then parked on `<topic>.DLT` |
| Two requests race (verify vs. sweeper vs. consumer) | `@Version` optimistic locking on the transaction plus single-use OTP consumption |

---

## Services

| Service | Port | Responsibility | Stores / Uses |
|---|---|---|---|
| **api-gateway** | 8080 | Single entry point: JWT validation, role checks, internal-endpoint lockdown, routing, rate limiting per user/IP | Redis |
| **account-service** | 8081 | Account lifecycle, balances, debit/credit, blocking; consumes `transaction.completed` and `fraud.detected` | MySQL, Kafka |
| **transaction-service** | 8082 | Transfer orchestration, saga state, OTP issue and verify, compensation, timeout sweeper | MySQL, Redis, Kafka, Feign |
| **payment-service** | 8083 | Razorpay order creation, webhook handling, payment events | MySQL, Kafka |
| **fraud-service** | 8084 | Rule-based screening of every initiated transfer | Redis, Kafka, Feign |
| **notification-service** | 8085 | Reacts to events and emits debit/credit/OTP/fraud/refund alerts (currently logged) | Kafka |

Gateway routes and rate limits (per authenticated user, falling back to client IP):

| Route | Target | Replenish rate | Burst |
|---|---|---|---|
| `/api/v1/accounts/**` | account-service | 10 req/s | 20 |
| `/api/v1/transactions/**` | transaction-service | 10 req/s | 20 |
| `/api/v1/payments/**` | payment-service | 5 req/s | 10 |

---

## Kafka Topics

| Topic | Producer | Consumer(s) | Purpose |
|---|---|---|---|
| `transaction.initiated` | transaction | fraud | Request fraud screening |
| `fraud.check.clean` | fraud | transaction | Transfer passed screening |
| `verification.required` | fraud | transaction | Transfer needs OTP step-up |
| `transaction.otp.generated` | transaction | notification | Deliver OTP to customer |
| `transaction.completed` | transaction | account, notification | Credit receiver, send alerts |
| `transaction.refunded` | transaction | notification | Refund confirmation |
| `fraud.detected` | transaction | account, notification | Block account, alert customer |
| `payment.completed` / `payment.failed` | payment | notification | Payment outcome alerts |

---

## Fraud Detection Rules

Evaluated in order; the first match routes the transfer to OTP verification. Thresholds live in `fraud-service/src/main/resources/application.yaml`.

| # | Rule | Logic | Default |
|---|---|---|---|
| 1 | **Velocity** | Redis `INCR` counter per account with a 60 s TTL; flag if the count exceeds the limit | > 5 transfers / minute |
| 2 | **Amount anomaly** | Compare amount to a running average kept in Redis; suspicious amounts never raise the baseline | > 3× average |
| 3 | **Balance ratio** | Compare amount to the sender's balance *before* the transfer (the debit has already happened, so the amount is added back) | > 90 % of balance |

---

## Tech Stack

| Layer | Technology |
|---|---|
| Language / runtime | Java 25 |
| Framework | Spring Boot 4.1, Spring Cloud 2025.1 (OpenFeign, Gateway WebFlux) |
| Messaging | Apache Kafka 4.1 (KRaft mode) |
| Data | MySQL 8.4 (Spring Data JPA / Hibernate), Redis 8 |
| Security | JWT (HS256, jjwt) at the gateway, HMAC webhook verification |
| Payments | Razorpay Java SDK |
| Build | Maven (wrapper included in every service) |
| Infrastructure | Docker, Docker Compose, health checks, memory/CPU limits, non-root containers |
| Testing / CI | JUnit 5, Mockito, shell end-to-end test, GitHub Actions, Gitleaks |

---

## Getting Started

### Prerequisites

- Docker with Compose v2
- Git, Bash (Git Bash or WSL on Windows), OpenSSL, curl, Python 3 (used by the helper scripts)
- JDK 25 only if you want to run services outside Docker

### Run everything with Docker

```bash
git clone https://github.com/ShaberManzoor/banking-system.git
cd banking-system

bash scripts/init-local-env.sh               # creates .env with random credentials and a JWT secret
docker compose up -d --build --wait          # MySQL, Redis, Kafka and all six services
bash scripts/app-smoke-test.sh               # every service reports healthy
bash scripts/e2e-test.sh                     # full saga: auth, transfer, fraud, OTP lockout, refunds
```

Only the gateway (`127.0.0.1:8080`) and the infrastructure ports are published, all on loopback. The services themselves are reachable only inside the Docker network.

### Authentication

There is no login service yet (see the roadmap). For local testing, mint a short-lived token signed with the `JWT_SECRET` from `.env`:

```bash
TOKEN=$(bash scripts/dev-token.sh alice USER)          # normal user
ADMIN=$(bash scripts/dev-token.sh admin USER,ADMIN)    # can block accounts
curl -H "Authorization: Bearer $TOKEN" http://localhost:8080/api/v1/accounts/<accountNumber>
```

### Run services from your IDE (optional)

Easiest: let the helper start the infrastructure, load `.env` and run one service (use one terminal per service):

```bash
bash scripts/run-service.sh account-service
```

Or do it by hand. Start only the infrastructure, export the variables, then run:

```bash
docker compose up -d --wait mysql redis kafka
set -a; source .env; set +a
cd account-service && ./mvnw spring-boot:run
```

> In IntelliJ, add the variables from `.env` to the run configuration (for example with the EnvFile plugin). `Connection refused` on port 3306 always means the MySQL container is not running.

All settings have localhost defaults and are overridden by environment variables:

| Variable | Used by | Purpose |
|---|---|---|
| `ACCOUNT_DB_PASSWORD`, `TRANSACTION_DB_PASSWORD`, `PAYMENT_DB_PASSWORD` | respective service | Per-service MySQL password from `.env` |
| `REDIS_PASSWORD` | transaction, fraud, gateway | Redis password from `.env` |
| `JWT_SECRET` (+ optional `JWT_ISSUER`) | gateway | HS256 secret, at least 32 characters |
| `RAZORPAY_KEY_ID`, `RAZORPAY_KEY_SECRET`, `RAZORPAY_WEBHOOK_SECRET` | payment | Your own sandbox credentials; payments are disabled while empty |
| `MYSQL_HOST`, `KAFKA_BOOTSTRAP_SERVERS`, `REDIS_HOST`, `ACCOUNT_SERVICE_URL`, ... | all | Default to localhost |

Start order: **account → transaction / fraud / payment / notification → api-gateway**.

### Run the unit tests

```bash
cd account-service && ./mvnw verify        # repeat per service; no infrastructure required
```

---

## API Reference

All requests go through the gateway at `http://localhost:8080` and need `Authorization: Bearer <JWT>` unless noted. Errors use a uniform JSON body: `{ "timestamp", "status", "error", "message" }`.

### Accounts

| Method | Endpoint | Access | Description |
|---|---|---|---|
| `POST` | `/api/v1/accounts` | user | Create an account (201) |
| `GET` | `/api/v1/accounts/{accountNumber}` | user | Get account details |
| `GET` | `/api/v1/accounts/{accountNumber}/balance` | user | Get balance |
| `PUT` | `/api/v1/accounts/{accountNumber}/block` | **admin** | Block an account |
| `PUT` | `/api/v1/accounts/{n}/deduct`, `/credit` | **internal only** | Saga steps; the gateway always returns 403 for these |

### Transactions

| Method | Endpoint | Description |
|---|---|---|
| `POST` | `/api/v1/transactions/transfer` | Start a transfer saga (201, status `PROCESSING`) |
| `GET` | `/api/v1/transactions/{transactionId}` | Get a transaction |
| `GET` | `/api/v1/transactions/account/{accountNumber}` | History (sent and received, newest first) |
| `POST` | `/api/v1/transactions/{transactionId}/verify` | Submit the OTP: body `{ "otp": "123456" }` |

Status codes worth knowing: `400` validation, `401` bad token or wrong OTP, `403` forbidden, `409` wrong transaction state, `422` insufficient funds.

### Payments

| Method | Endpoint | Access | Description |
|---|---|---|---|
| `POST` | `/api/v1/payments/create-order` | user | Create a Razorpay order (201) |
| `POST` | `/api/v1/payments/webhook` | public, **HMAC-signed** | Razorpay webhook receiver |

---

## Example Walkthrough

```bash
GW=http://localhost:8080
TOKEN=$(bash scripts/dev-token.sh alice USER)
H=(-H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json')

# 1. Create two accounts
curl -s "${H[@]}" -X POST $GW/api/v1/accounts -d '{
  "accountHolderName":"Alice","email":"alice@example.com","phone":"9000000001",
  "accountType":"SAVINGS","initialDeposit":50000}'
curl -s "${H[@]}" -X POST $GW/api/v1/accounts -d '{
  "accountHolderName":"Bob","email":"bob@example.com","phone":"9000000002",
  "accountType":"SAVINGS","initialDeposit":1000}'

# 2. Transfer (use the account numbers returned above)
curl -s "${H[@]}" -X POST $GW/api/v1/transactions/transfer -d '{
  "senderAccountNumber":"<ALICE_ACC>","receiverAccountNumber":"<BOB_ACC>",
  "amount":500,"description":"rent"}'

# 3. Poll until COMPLETED
curl -s "${H[@]}" $GW/api/v1/transactions/<TRANSACTION_ID>

# 4. Trigger the OTP path: a transfer above 90% of the balance is flagged.
#    In demo mode the OTP appears in the notification-service log:
docker compose logs notification-service | grep "OTP"
curl -s "${H[@]}" -X POST $GW/api/v1/transactions/<TRANSACTION_ID>/verify -d '{"otp":"<OTP>"}'
```

---

## Design Decisions

**Why choreography instead of an orchestrator?**
Each service reacts to events and owns its own step, so there is no central coordinator to become a single point of failure. The trade-off is that the flow is implicit across services, which is why the diagram above exists.

**Why debit first, then screen?**
Reserving funds up front prevents a second concurrent transfer from spending the same money while screening is in flight. The cost is that failures must be handled by compensation (refund) rather than a simple rollback.

**Why Redis for OTPs and velocity counters?**
Both are short-lived and high-churn. TTL expiry gives automatic OTP invalidation and sliding-window counters with no cleanup jobs.

**Why Kafka KRaft?**
Keeps the local footprint to one broker container.

**Why pessimistic locking for balances but optimistic locking for sagas?**
Balance changes are short and contended, so `SELECT ... FOR UPDATE` is simplest and safest. Saga state changes are rare conflicts that should fail loudly and be retried, which `@Version` gives for free.

**Why an idempotency ledger instead of exactly-once delivery?**
Kafka (like any network) is at-least-once in practice. Making the *effect* idempotent, keyed per operation and committed in the same DB transaction as the balance change, is the reliable way to get exactly-once results.

**Why database-per-service?**
Services can evolve and scale independently; cross-service consistency is achieved through events instead of shared tables.

---

## Project Structure

```text
banking-system/
├── api-gateway/            # Spring Cloud Gateway, Redis rate limiter
├── account-service/        # Accounts, balances, blocking
├── transaction-service/    # Transfer saga, OTP, compensation
├── payment-service/        # Razorpay integration
├── fraud-service/          # Rule-based fraud engine
├── notification-service/   # Event-driven alerts
├── infrastructure/mysql/   # Per-service schema and user provisioning
├── scripts/                # init-local-env, dev-token, smoke tests, e2e-test
├── .github/workflows/      # CI: unit tests, image build, e2e, secret scan
├── docs/                   # Local infrastructure notes
└── docker-compose.yml      # MySQL, Redis, Kafka and the six services
```

---

## Author

**Shaber Manzoor   |**
[GitHub](https://github.com/ShaberManzoor)
