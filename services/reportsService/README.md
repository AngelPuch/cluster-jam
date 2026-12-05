# Reports Service

NestJS service for RF31/RF32 and CU-10: administrative sales, refunds, order
states and best-selling garments. This first increment provides HTTP startup,
configuration, safe JSON logs, OpenAPI and a container image. PostgreSQL
projections, RabbitMQ consumers and authenticated report queries follow in
separate increments; no business report endpoint is exposed yet.

## Local development

Use Node.js 22+ from this directory:

```powershell
npm ci --ignore-scripts --no-audit --no-fund
Copy-Item .env.example .env
npm run start:dev
```

- `http://localhost:8087/health/live`: HTTP liveness only.
- `http://localhost:8087/docs`: Swagger UI.
- `http://localhost:8087/openapi.json`: implemented contract.

No database or broker is required for this bootstrap. Staging/production
require the three TLS files in `.env.example` and the gateway client certificate.

## Pipeline

CI builds, lints and checks formatting without running automated tests or
starting dependency containers. Pull requests build the image; pushes to
`main` also publish `<DOCKERHUB_USERNAME>/cluster-jam-reports` with `latest`
and commit SHA tags, using `DOCKERHUB_USERNAME` and `DOCKERHUB_TOKEN` secrets.

The pipeline also dispatches published image digests to cluster-jam-deploy. Set
SONAR_REPORTS_ENABLED=true after provisioning its Sonar project and credentials;
that optional analysis does not run tests or generate a coverage report.
