<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="brand/postfly-logo-dark.svg">
    <img src="brand/postfly-logo-light.svg" alt="Postfly" width="260">
  </picture>
</p>

<p align="center">Open source, self-hosted webhook gateway.</p>

<p align="center">
  <img src=".github/assets/postfly-flow.svg" width="880"
       alt="Webhooks from Stripe, GitHub and other senders flow into Postfly, which verifies, stores, routes and retries them on the way to your services">
</p>

Postfly sits between webhook senders (Stripe, GitHub, Shopify or any other service) and your own
services. It is built for receiving webhooks reliably, and it runs as one container plus
PostgreSQL: no Redis, no Kafka, no other services.

> **Status: early development.** Postfly receives, verifies, stores, routes and delivers
> webhooks. Everything is set up and inspected in its web UI, or through [its API](docs/api.md)
> with an API key. It deletes events after 90 days, or as long as
> [you set](docs/configuration.md#old-events). There is no released image yet.

## What it does

1. **Receive** webhooks on stable URLs.
2. **Verify** provider signatures against the raw request bytes.
3. **Store** every request durably before acknowledging it.
4. **Route** each event to one or more destinations, with optional filter rules.
5. **Deliver** with retries, exponential backoff and jitter.
6. Let you **inspect** every event and delivery attempt, and **replay** them, in the web UI or
   through the API.

## Run it

You need Docker.

```sh
git clone https://github.com/postflyhq/postfly.git
cd postfly
docker compose -f deploy/compose.yml -f deploy/compose.build.yml up --build
```

Then open <http://localhost:8080>. The [health checks](docs/configuration.md#health-checks) are
at `/actuator/health/liveness` and `/actuator/health/readiness`, and the
[metrics](docs/configuration.md#metrics), for Prometheus, at `/actuator/prometheus` once you
set a token for them. With `POSTFLY_LOG_FORMAT=json`, the [log](docs/configuration.md#the-log)
is a JSON object on each line, for the tools that collect logs.

There is no released image yet, so the second file builds Postfly from the source.
[deploy/compose.yml](deploy/compose.yml) alone is all it takes once there is one: it needs no
settings and no other file.

On its first start Postfly makes the key that it encrypts stored secrets with, and keeps it in
the volume `postfly-data`. Back it up as well as the database: without the key those secrets
cannot be read (see [Encryption key](docs/configuration.md#encryption-key)). All settings are
in [docs/configuration.md](docs/configuration.md).

A new instance has no admin. The page that opens creates the account, for whoever gets there
first. For an instance that others can reach, set `POSTFLY_ADMIN_EMAIL` and
`POSTFLY_ADMIN_PASSWORD` in `deploy/.env` instead, so that the account is yours from the start
(see [The admin account](docs/configuration.md#the-admin-account)).

The web UI has the sources: create one, and its page shows the URL that its webhooks go to and
a `curl` command to try it with. It has the destinations, with their headers and signing
secrets, and sends a test request to one. It connects a source to a destination, with the
filter rules that pick the events and the retry policy of the deliveries. It lists the events
that Postfly received, and shows each one with its headers, its body and its deliveries. It
lists the destinations where deliveries failed, and sends them again. Its settings create
and revoke the API keys, and show the version of Postfly.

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

On its first start the backend makes the key that it encrypts stored secrets with, and keeps it
in `backend/data/encryption.key`. Keep that file for as long as you keep the database: the
backend does not start on a database that was set up with another key
(see [Encryption key](docs/configuration.md#encryption-key)). To use another database, set
`POSTFLY_DATABASE_URL` (a JDBC URL), `POSTFLY_DATABASE_USERNAME` and
`POSTFLY_DATABASE_PASSWORD`.

To skip the database, run `./mvnw spring-boot:test-run` instead. It starts the backend with its
own PostgreSQL container and a fixed test key, and throws the data away when it stops.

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

This needs the database too, as above.

### Checks

These are the checks CI runs:

```sh
(cd backend && ./mvnw verify)
pnpm format:check
pnpm exec turbo run lint typecheck test build
```

The backend tests start PostgreSQL in a container, so Docker must be running. The project's
conventions are in [AGENTS.md](AGENTS.md).

CI also drives a browser through the web app, as the backend serves it:

```sh
pnpm --filter web exec playwright install chromium
pnpm --filter web e2e
```

The first command downloads the browser, once. The second one builds the web app, starts the
backend on port 18080 with a PostgreSQL container of its own, and runs the tests in
`apps/web/e2e/`. It needs JDK 25 and Docker, and throws its data away when it is done.

### After a change of the API

The API describes itself in an OpenAPI document, at `/api/openapi.json`. The repository has a
copy of it in `apps/web/lib/api/openapi.json`, and the types of the web app's API client in
`apps/web/lib/api/schema.d.ts` are generated from that copy. `./mvnw verify` fails while the
copy is not the document that the API serves, and CI fails while the types are not the ones of
the copy. Write both again after a change of the API:

```sh
(cd backend && ./mvnw test -Dtest=OpenApiCopyTests -Dpostfly.openapi.write=true)
pnpm --filter web generate:api
```

### Load test

`deploy/loadtest/run.sh` measures how many webhooks Postfly takes in a second and how long it
takes to answer one. [deploy/loadtest/README.md](deploy/loadtest/README.md) says how to read
the result, and has the numbers of the last measured run.

## Contributing

Contributions are welcome. Sign off your commits with `git commit -s` to certify the
[Developer Certificate of Origin](https://developercertificate.org/). There is no CLA.

To add signature verification for another provider, follow
[docs/adding-a-verifier.md](docs/adding-a-verifier.md).

## License

Postfly is licensed under the [Apache License 2.0](LICENSE). See also [NOTICE](NOTICE).
