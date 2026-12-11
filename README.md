<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="brand/postfly-logo-dark.svg">
    <img src="brand/postfly-logo-light.svg" alt="Postfly" width="260">
  </picture>
</p>

<p align="center">Open source, self-hosted webhook gateway.</p>

Postfly sits between webhook senders (Stripe, GitHub, Shopify or any other service) and your own
services. It is built for receiving webhooks reliably, and it runs as one container plus
PostgreSQL: no Redis, no Kafka, no other services.

> **Status: early development.** The repository currently holds the project skeleton. The app
> starts, connects to PostgreSQL and serves a placeholder page. The features below are being
> built and are not available yet.

## What it will do

1. **Receive** webhooks on stable URLs.
2. **Verify** provider signatures against the raw request bytes.
3. **Store** every request durably before acknowledging it.
4. **Route** each event to one or more destinations, with optional filter rules.
5. **Deliver** with retries, exponential backoff and jitter.
6. Let you **inspect** every event and delivery attempt, and **replay** them from a web UI.

## Run it

You need Docker.

```sh
git clone https://github.com/lazardj/postfly.git
cd postfly
docker compose -f deploy/docker-compose.yml up --build
```

Then open <http://localhost:8080>. The health check is at `/actuator/health`.

## Development

You need JDK 25, Node.js 26, pnpm and Docker.

### Backend

The backend runs on port 8080 and needs PostgreSQL 18. This starts a database with the
credentials the backend uses by default:

```sh
docker run --name postfly-dev-db --detach --publish 5432:5432 \
  --env POSTGRES_USER=postfly --env POSTGRES_PASSWORD=postfly --env POSTGRES_DB=postfly \
  postgres:18
```

Then start the backend:

```sh
cd backend
./mvnw spring-boot:run
```

To use another database, set `POSTFLY_DATABASE_URL` (a JDBC URL), `POSTFLY_DATABASE_USERNAME`
and `POSTFLY_DATABASE_PASSWORD`.

To skip the database step, run `./mvnw spring-boot:test-run` instead. It starts the backend with
its own PostgreSQL container and throws the data away when it stops.

### Web app

```sh
pnpm install
pnpm dev
```

The web app runs on <http://localhost:3000> and proxies `/api` requests to the backend on
`http://localhost:8080`. Set `POSTFLY_DEV_API_URL` to proxy to another address.

The proxy exists only in development. In production the web app is a static export that the
backend serves itself. To try that locally, build the web app and point the backend at the
output:

```sh
pnpm build
cd backend
SPRING_WEB_RESOURCES_STATIC_LOCATIONS=file:../apps/web/out/ ./mvnw spring-boot:run
```

### Checks

These are the checks CI runs:

```sh
(cd backend && ./mvnw verify)
pnpm format:check
pnpm exec turbo run lint typecheck build
```

The backend tests start PostgreSQL in a container, so Docker must be running. The project's
conventions are in [AGENTS.md](AGENTS.md).

## Contributing

Contributions are welcome. Sign off your commits with `git commit -s` to certify the
[Developer Certificate of Origin](https://developercertificate.org/). There is no CLA.

## License

Postfly is licensed under the [Apache License 2.0](LICENSE). See also [NOTICE](NOTICE).
