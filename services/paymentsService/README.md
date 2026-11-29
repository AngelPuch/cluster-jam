# Cluster JAM Payments Service

NestJS/TypeScript service for the financial participant in the Orders-orchestrated
purchase saga. It provides HTTP health, PostgreSQL persistence, command validation,
safe logs/errors and the Stripe test-mode payment preparation core. The core
persists operation identity before calling Stripe, then saves the result with
inbox and a pending outbox event in one transaction. RabbitMQ consumes enable
commands with manual ACK after commit and publishes outbox every five seconds.
Signed payment/refund webhooks, cancellation and full-refund commands are implemented.
Authenticated buyers can query their own payment and request PaymentSheet access.

## Run locally

Use Node 22+ and Docker Compose. From this service directory:

```powershell
npm ci --ignore-scripts --no-audit --no-fund
Copy-Item .env.example .env
# Set three distinct database passwords in the private .env.
docker compose --env-file .env -f ../../infra/payments/compose.yaml up -d --wait
npm run migration:run
npm run start:dev
```

| URL                                  | Purpose                                            |
| ------------------------------------ | -------------------------------------------------- |
| `http://localhost:8085/health/live`  | Process liveness, independent of PostgreSQL.       |
| `http://localhost:8085/health/ready` | Database and migration readiness; 503 until ready. |
| `http://localhost:8085/docs`         | Swagger UI.                                        |
| `http://localhost:8085/openapi.json` | Implemented HTTP contract.                         |

`GET /api/v1/payments/:paymentId` returns the owner's payment/refund status.
`GET /api/v1/payments/:paymentId/client-secret` returns PaymentSheet access only
while the payment is pending, the reservation is active and Stripe is payable.
Both require the existing Supabase access token as `Authorization: Bearer ...`.
Set `SUPABASE_URL` to the same public project used by Auth/Profile; issuer and
JWKS are derived from that trusted project. ES256/RS256 signatures, expiry,
audience and authenticated user identity are checked locally with cached keys.
Other buyers receive 404. Secrets stay out of storage/logs/AMQP and responses use
`Cache-Control: no-store`. Missing identity configuration/keys returns 503.

Stripe sends signed snapshot events to `POST /api/v1/webhooks/stripe`.
Set its separate `STRIPE_WEBHOOK_SECRET` in the private `.env` and subscribe to
`payment_intent.succeeded`, `payment_intent.canceled`,
`payment_intent.payment_failed`, `payment_intent.processing`, `refund.created`,
`refund.updated` and `refund.failed`.
The endpoint verifies the signature over the original body, reads the current
PaymentIntent through the SDK outside SQL, then commits state, inbox and outbox.
Repeated/late events cannot duplicate credit or undo paid/refunded money.
A reusable card decline stays pending. Missing configuration/dependencies return
a non-success response for retry.

The local database uses loopback port 5437, database `payments_db` and runtime
role `app_pagos`. `migrator_pagos` owns schema `app` and applies versioned
migrations using `PAYMENTS_MIGRATION_PASSWORD`. The API has DML permissions only.
TypeORM never synchronizes the schema or runs migrations automatically.
Readiness checks database access and the required migration, not Stripe or AMQP.
The HTTP process stays live when PostgreSQL is unavailable.

The schema contains `pago`, `reembolso`, `inbox_pagos` and `outbox_pagos`.
It enforces one payment per order, one full refund per payment, MXN integer
cents and consumer/message deduplication. Stripe event IDs can use a separate
inbox consumer. No card data, client secrets or webhook payloads are stored.
See [the saga message contract](../../contracts/events/payments.v1.md).

`STRIPE_SECRET_KEY` accepts test keys only. Without it, the command consumer stays
paused and commands remain queued; outbox publication and HTTP health still work.
Creation uses a stable order idempotency key and does not confirm or accredit
payment. An expired reservation is rejected only if no creation was attempted.
An uncertain creation older than 23 hours requires manual recovery instead of
reusing a potentially expired Stripe key. Client secrets are not persisted.

To enable local AMQP, start `infra/rabbitmq/compose.yaml`, then run
`python infra/ci/provision-payments-broker.py` from the root with
`PAYMENTS_BROKER_ADMIN_PASSWORD` and `PAYMENTS_RABBITMQ_PASSWORD` in the shell.
Set `RABBITMQ_ENABLED=true` and the provisioned account's `RABBITMQ_URI` in `.env`.
Staging/production require AMQPS with verified TLS; a private CA is optional.
The runtime account only reads its queue and publishes `payments.events`.
Invalid commands or three exhausted technical attempts go to the native DLQ;
manual replay preserves the message ID. Cancellation checks Stripe before writing,
uses `payment:cancel:<paymentId>` and resolves uncertain responses by reading the
same intent. A concurrent charge is credited for Orders to request a refund;
only confirmed zero-charge cancellation produces a no-charge result.
Full refunds use one persisted operation per payment and the key
`payment:refund:<paymentId>`. Pending refunds retain `PAGADO`; only confirmed full
success sets `REEMBOLSADO` and publishes a result. Failed operations keep their
provider reference for review rather than creating another refund automatically.
Unknown creation results older than 23 hours require manual recovery.
Apply migrations before restarting an updated consumer.

Use `.env.example` for configuration. Staging/production require `DB_SSL=true`
and a trusted PostgreSQL certificate; `DB_CA_PATH` supplies a private CA when
needed. Keep credentials out of Git and leave the local Compose on development.

## Checks and image

```powershell
npm run build
npm run typecheck
npm run lint
npm run format:check
npm test
```

Tests use the real Stripe SDK against a local HTTP fixture, without credentials
or external Stripe calls. CI also runs a PostgreSQL scenario covering migrations,
financial constraints, lost responses, SQL rollback, RabbitMQ duplicate delivery,
reconnection, native DLQ and pending outbox recovery after an unroutable publish.
Webhook checks cover signatures, duplicate/late events and early payment credit.
Live Stripe sandbox verification still requires a private test key.
To opt in locally, use an initialized local `payments_test_*` database and set
`PAYMENTS_VERIFY_POSTGRES=true`, its connection variables and migration password.
The integration fixture leaves records in that disposable database.
AMQP integration also requires `PAYMENTS_VERIFY_RABBITMQ=true`, a provisioned
loopback `payments_test_*` vhost and `PAYMENTS_TEST_RABBITMQ_URI` for its admin.
Provision it with `PAYMENTS_RABBITMQ_VHOST` set to that test vhost name;
its runtime user is `<test-vhost>-consumer`.

From the repository root, build the non-root runtime image with:

```powershell
docker build -f services/paymentsService/Dockerfile -t cluster-jam/payments:local .
```

The image listens on port 8080 by default. Supply database configuration at
runtime. PostgreSQL and the API remain separate processes; this increment
does not add gateway routes or configure a deployed Stripe webhook.
