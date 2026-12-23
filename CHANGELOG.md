# Changelog

What changed in each release of Postfly. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and the versions follow
[Semantic Versioning](https://semver.org/spec/v2.0.0.html). Until 1.0, a new minor version can
still change a setting or a part of the API, and its notes say so.

## [0.1.0] - 2026-12-23

The first release of Postfly: a self-hosted gateway for the webhooks that come to you. Start it
with the [quickstart](https://github.com/postflyhq/postfly/blob/main/docs/quickstart.md).

### Added

- Sources, each with a stable URL, that check the signatures of GitHub, Stripe and any sender
  that signs the body with an HMAC, against the bytes as they came.
- Every webhook stored in PostgreSQL, byte for byte, before its sender gets an answer, and one
  that is sent twice stored once.
- Connections that route a source to one or more destinations, with filter rules on the
  headers and the body.
- Deliveries at least once, with an `Idempotency-Key` and a signature for the destination to
  check, retried with exponential backoff and jitter, and with `Retry-After`.
- A limit on the requests that a destination gets at once, a pause, and a test request.
- A web UI with a dashboard, the events with their headers, bodies and attempts, the failed
  deliveries, and replays and retries, one at a time or of every failed delivery at a
  destination.
- An API for everything that the web UI does, with API keys and an OpenAPI document.
- Secrets encrypted in the database, a check of the address of every attempt against internal
  addresses, and a limit on failed sign-ins.
- Health checks, Prometheus metrics, a JSON log, and the deletion of events after 90 days.
- One image for `linux/amd64` and `linux/arm64`, and a Compose file that starts it with
  PostgreSQL.
