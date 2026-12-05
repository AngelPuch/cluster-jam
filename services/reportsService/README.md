# Reports Service

NestJS/TypeORM service for RF31/RF32 and CU-10. It owns a PostgreSQL read model
for administrative sales and refunds. Event consumers and report queries follow
in separate increments; this version exposes health and OpenAPI only.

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
deduplication key for the forthcoming consumer. No other service database is read.
Orders states, order lines and cancelled-order filtering await its event contract.

## Pipeline

CI compiles, checks formatting and runs ESLint, without automated tests or
database/broker containers. PRs build the image; pushes to `main` also publish
`<DOCKERHUB_USERNAME>/cluster-jam-reports` with `latest` and commit SHA tags using
`DOCKERHUB_USERNAME` and `DOCKERHUB_TOKEN` secrets. Staging/production require
verified PostgreSQL TLS and the three gateway mTLS files from `.env.example`.

The pipeline dispatches published image digests to cluster-jam-deploy. Enable
SONAR_REPORTS_ENABLED after provisioning its Sonar project; CI does not run tests.
