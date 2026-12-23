# Contributing to Postfly

Contributions are welcome: a bug report, a fix, a better guide, or a verifier for another
provider. This page says how to build Postfly, how to run its checks, and how to send a change.

## Before you start

- **Open an issue first** for anything larger than a small fix, so that we agree on the way
  before you put work into it.
- **Postfly 0.1 has a list of what it does not do yet,** such as payload transformations or
  alerts: see [Out of scope for v0.1](AGENTS.md#out-of-scope-for-v01). Propose such a feature in
  an issue instead of building it.
- **The conventions of the project are in [AGENTS.md](AGENTS.md):** how the code is laid out,
  how it is tested, and the rules that each part keeps. People and coding agents follow the same
  file.

## Development

You need JDK 25, Node.js 26, pnpm and Docker.

### The whole stack

This builds the image from the checkout and starts it with its database, as a user would:

```sh
git clone https://github.com/postflyhq/postfly.git
cd postfly
docker compose -f deploy/compose.yml -f deploy/compose.build.yml up --build
```

Then open <http://localhost:8080>. The second file builds the image under the name
`postfly:local`, so that it is never taken for the released one.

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

The backend tests start PostgreSQL in a container, so Docker must be running.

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

## Sending a change

- **One change per pull request,** in small commits. A commit message follows
  [Conventional Commits](https://www.conventionalcommits.org/), such as
  `fix(backend): ...` or `feat(web): ...`.
- **Sign off every commit** with `git commit -s`, to certify the
  [Developer Certificate of Origin](https://developercertificate.org/). There is no CLA.
- **Every behavior that a change promises has a test,** and the guides in `docs/` change in the
  same pull request as the behavior that they describe.
- **The checks above pass** before a pull request is reviewed. CI runs them on every pull
  request.

To add signature verification for another provider, follow
[docs/adding-a-verifier.md](docs/adding-a-verifier.md).
