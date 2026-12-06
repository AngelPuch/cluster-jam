# Reports Service

NestJS/TypeORM service for RF31/RF32 and CU-10. It owns a PostgreSQL read model
for administrative sales and refunds. Consumes confirmed payment/refund events; administrative queries follow in the next increment.

## Run locally

Use Node.js 22+ and Docker Compose from this directory:

```powershell
npm ci --ignore-scripts --no-audit --no-fund
Copy-Item .env.example .env
# Set three distinct local database passwords in .env.
docker compose --env-file .env -f ../../infra/reports/compose.yaml up -d --wait
npm run migration:run
npm run start:dev
```

Local URLs: `http://localhost:8087/health/live`, `/health/ready`, `/docs` and
`/openapi.json`. Liveness does not depend on PostgreSQL; readiness returns 503
until the required migration is present. Readiness does not yet assess event lag.
Migrations use `migrator_reports`; the API uses the restricted `app_reports` role.
Database synchronization and automatic migrations at API startup are disabled.

## Read model

`payment_facts` and `refund_facts` store confirmed MXN amounts in integer cents,
order/payment IDs, source message IDs and confirmation/processing timestamps.
`confirmed_at` will use the success event's `occurredAt`; it is not an independent
Stripe timestamp. Refunds can arrive before payments, so the two local fact
tables have no foreign key between them. `reports_inbox` provides a transactional
deduplication key for the consumer. No other service database is read.
Orders states, order lines and cancelled-order filtering await its event contract.

## Pipeline

CI compiles, checks formatting and runs ESLint, without automated tests or
database/broker containers. PRs build the image; pushes to `main` also publish
`<DOCKERHUB_USERNAME>/cluster-jam-reports` with `latest` and commit SHA tags using
`DOCKERHUB_USERNAME` and `DOCKERHUB_TOKEN` secrets. Staging/production require
verified PostgreSQL TLS and the three gateway mTLS files from `.env.example`.

## Financial events

Provision the broker using the existing local Python or VM shell initializer,
including a private RABBITMQ_REPORTS_PASSWORD. Enable RABBITMQ_ENABLED and set
RABBITMQ_URI in the private service environment. The read-only consumer uses
reports.payments.v1, bound only to payment/refund success on payments.events.
ACK follows the SQL commit; invalid/conflicting or technically exhausted events
go to reports.payments.v1.dlq. Three brief technical attempts precede rejection.
The consumer reconnects every five seconds. Duplicate messages and business
duplicates preserve the first confirmation date and amount.

Optional local regression checks: initialize a disposable loopback reports_test_*
database, supply APP_ENV=test and its DB variables, set REPORTS_TEST_POSTGRES=true,
then run npm test. CI does not run these checks.

CI publishes image digests and dispatches deployment. Sonar analysis is opt-in
with SONAR_REPORTS_ENABLED after provisioning; no tests run in CI.
