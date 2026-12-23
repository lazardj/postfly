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

Postfly receives the webhooks of Stripe, GitHub and any other service on stable URLs, checks
their signatures, and stores every one before it answers. Then it delivers each one to your own
services, tries again when they fail, and keeps every webhook and every attempt for you to look
at and send again, in its web UI or through its API. It runs where you run it, as one container
next to PostgreSQL: no Redis, no Kafka, no other services.

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset=".github/assets/screenshot-dark.png">
    <img src=".github/assets/screenshot-light.png" width="880"
         alt="The page of a Stripe webhook in Postfly: when it came, that its signature was checked, and its deliveries to two destinations, one of which succeeded while the other is being tried again">
  </picture>
</p>

> **Status: 0.1, the first release.** Until 1.0, a new version can still change a setting or a
> part of the API. Its notes say so.

## Quickstart

You need Docker with Compose.

```sh
curl -fsSLO https://raw.githubusercontent.com/postflyhq/postfly/main/deploy/compose.yml
docker compose up -d
```

Then open <http://localhost:8080>, create the admin account, create a source, and point Stripe
or GitHub at it. [The quickstart](docs/quickstart.md) goes through it step by step, and delivers
a first webhook in about ten minutes, with nothing else to install.

On its first start Postfly makes the key that it encrypts stored secrets with, and keeps it in
the volume `postfly-data`. Back it up as well as the database: without the key those secrets
cannot be read (see [Backup and upgrade](docs/backup-and-upgrade.md)).

### With a PostgreSQL of your own

Postfly is one container. It needs PostgreSQL 18 or newer, an empty database, and a user that
may create tables in it:

```sh
docker run -d --name postfly --restart unless-stopped --stop-timeout 70 -p 8080:8080 \
  -e POSTFLY_DATABASE_URL=jdbc:postgresql://db.example.com:5432/postfly \
  -e POSTFLY_DATABASE_USERNAME=postfly \
  -e POSTFLY_DATABASE_PASSWORD='the password of the user' \
  -v postfly-data:/data \
  ghcr.io/postflyhq/postfly:latest
```

[Without Compose](docs/quickstart.md#without-compose) says more about it.

## Features

- **Stable URLs.** Every source has its own, at `/in/` and a slug that cannot be guessed.
- **Signatures checked** as GitHub and Stripe sign, and for any sender that signs the body with
  an HMAC, against the bytes as they came. A webhook that is not signed right is refused, and
  nothing of it is stored.
- **Stored before it is answered.** Every webhook is in PostgreSQL, byte for byte, before its
  sender gets an answer. One that is sent twice is stored once, known by the id of its provider,
  its body or a header.
- **Routed** from a source to one or more destinations, with filter rules on the headers and
  the body.
- **Delivered with retries,** with exponential backoff and jitter, `Retry-After`, a limit on the
  requests that a destination gets at once, and a pause. At least once, with an
  `Idempotency-Key`, and signed for the destination to check.
- **Everything to look at and send again.** Every event with its headers and its body, every
  attempt with the answer that it got. Replay an event, retry a delivery that failed, or every
  delivery that failed at a destination.
- **A dashboard** with what waits, what failed, and the webhooks and the attempts over time.
- **An API** for everything that the web UI does, with API keys and an OpenAPI document.
- **Safe by default.** Secrets encrypted in the database, a check of the address of every
  attempt against internal addresses, and a limit on failed sign-ins.
- **Ready to run.** Health checks, Prometheus metrics and a JSON log. It deletes events after 90
  days, or after as many as [you set](docs/configuration.md#old-events).
- **One container and PostgreSQL.** Several instances can share one database.

## For receiving

Postfly is for the webhooks that come to you: from your payment provider, your code host, your
shop. It is not for sending webhooks to your own customers, which is the work of an outbound
webhook platform. Hosted webhook gateways do much of what Postfly does, as a service. Postfly
runs where you run it, and the webhooks and their secrets stay there.

Version 0.1 checks the signatures of GitHub, Stripe and senders that sign with an HMAC. It does
not change payloads, send alerts or bring webhooks to a laptop through a tunnel.
[Out of scope for v0.1](AGENTS.md#out-of-scope-for-v01) has the whole list.

## Documentation

| Guide | What it is about |
|---|---|
| [Quickstart](docs/quickstart.md) | Start Postfly, and receive and deliver a first webhook. |
| [Providers](docs/providers.md) | GitHub, Stripe and other senders that sign with an HMAC. |
| [Deliveries](docs/deliveries.md) | What a destination gets, and how it checks and handles it. |
| [Retries](docs/retries.md) | When Postfly tries a delivery again. |
| [Filters](docs/filters.md) | Which events a connection sends. |
| [Configuration](docs/configuration.md) | Every setting. |
| [Security](docs/security.md) | HTTPS with Caddy, the secrets, and where Postfly may send. |
| [Backup and upgrade](docs/backup-and-upgrade.md) | What to back up, and how to move to a new version. |
| [The API](docs/api.md) | Everything that a program can ask and tell Postfly. |
| [Adding a verifier](docs/adding-a-verifier.md) | Signature verification for another provider. |

## Contributing

Contributions are welcome. [CONTRIBUTING.md](CONTRIBUTING.md) says how to build Postfly, how to
run its checks and how to send a change. Sign off your commits with `git commit -s` to certify
the [Developer Certificate of Origin](https://developercertificate.org/). There is no CLA.

Report a vulnerability privately, as [SECURITY.md](SECURITY.md) says, and not in an issue.

## License

Postfly is licensed under the [Apache License 2.0](LICENSE). See also [NOTICE](NOTICE).
