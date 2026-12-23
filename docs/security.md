---
title: Security
description: What Postfly protects and how, and what is yours to set up, such as HTTPS with a
  reverse proxy, the encryption key and where Postfly may send.
---

# Security

Postfly takes requests from the internet, keeps secrets, and sends requests from inside your
network. This guide says what Postfly does about each of these, and what is yours to set up.
The settings themselves are in [Configuration](configuration.md).

## What has to be open

Only the URLs of the sources, `/in/...`, have to be open to the internet: the providers send
their webhooks there. The web UI and the API, `/api/...`, are for the admin and the programs
with an API key. Put Postfly behind a reverse proxy that has HTTPS, as below, and let only
those reach the rest who should.

## HTTPS with Caddy

[Caddy](https://caddyserver.com) gets a certificate for a domain name by itself, renews it, and
sends whoever comes over HTTP to HTTPS. It needs a domain name whose DNS records point at the
server, and the ports 80 and 443 of the server open to the internet.

Next to `compose.yml`, write a file named `compose.override.yml`, which Compose reads by itself,
and in a folder named `caddy` a file named `Caddyfile`. Put your domain name in the place of
`postfly.example.com`, in both files.

`compose.override.yml`:

```yaml
services:
  caddy:
    image: caddy:2
    restart: unless-stopped
    ports:
      - "80:80"
      - "443:443"
      - "443:443/udp"
    volumes:
      - ./caddy:/etc/caddy
      - caddy-data:/data
      - caddy-config:/config
    networks:
      default:
        ipv4_address: 172.31.250.10

  postfly:
    # Reached through Caddy only.
    ports: !reset []
    environment:
      POSTFLY_PUBLIC_URL: https://postfly.example.com
      POSTFLY_TRUSTED_PROXIES: 172.31.250.10

networks:
  default:
    ipam:
      config:
        - subnet: 172.31.250.0/24

volumes:
  caddy-data:
  caddy-config:
```

`caddy/Caddyfile`:

```text
postfly.example.com {
	reverse_proxy postfly:8080
}
```

Then, in the folder of `compose.yml`:

```sh
docker compose down
docker compose up -d
```

`docker compose down` is there for a Postfly that ran before: its network had another address
block, and Docker gives it the new one only when it makes the network again. The volumes stay.

- **Postfly is reached through Caddy alone.** Its port 8080 is no longer open on the server.
- **Caddy has an address of its own,** `172.31.250.10`, and Postfly believes the headers
  `X-Forwarded-For` and `X-Forwarded-Proto` from that address and from no other (see
  [Behind a reverse proxy](configuration.md#behind-a-reverse-proxy)). Caddy sets both headers,
  and does not pass on what a client wrote in them. So Postfly knows the address that a sign-in
  comes from, and marks its cookies `Secure`.
- **If Docker refuses the address block,** because it overlaps with a network that is there,
  choose another one, and change the address of Caddy in both places with it.
- **The volume `caddy-data` keeps the certificates.** Without it, Caddy asks for new ones at
  every start, and the certificate authority limits how often it gives them.
- **The URLs of the sources start with `https://postfly.example.com` now.** A provider that
  has an old URL needs the new one.

### The webhooks for everyone, the rest for you

To let everyone reach the URLs of the sources, and only your own network reach the rest, the
`Caddyfile` refuses the others:

```text
postfly.example.com {
	@outside {
		not path /in/*
		not remote_ip 203.0.113.0/24
	}
	respond @outside 403
	reverse_proxy postfly:8080
}
```

Put the addresses of your office or of your VPN in the place of `203.0.113.0/24`, with spaces
between them. `private_ranges` stands for every private address. A request from elsewhere gets
`403` for anything but `/in/...`, the web UI, the API and the health checks too. The health
check of the Compose file is made inside the container, and does not go through Caddy.

`docker compose exec -w /etc/caddy caddy caddy reload` reads a changed `Caddyfile`.

## Webhooks

- **A source checks the signature of every webhook** that its verifier knows, with a comparison
  that takes the same time whatever the values are. A webhook without a signature, or with a
  wrong one, is refused, and nothing of it is stored. [Providers](providers.md) says what each
  verifier checks.
- **A source with the verifier None stores every request** that reaches its URL, and its slug
  is all that keeps others out. Leave the slug empty when you create the source, and Postfly
  makes one that cannot be guessed.
- **A webhook is stored whole, before it is answered,** and Postfly never sends it anywhere but
  to the destinations of its connections. Its body is never in the log.
- **A body has a limit**, of 1 MiB unless you change it
  ([Webhook body size](configuration.md#webhook-body-size)).

## Secrets

- **Postfly encrypts the secrets it keeps:** the secrets of the sources, and the signing secrets
  and the headers of the destinations. It uses AES-256-GCM, with the encryption key below.
- **A secret is shown once,** in the answer to the request that set it. After that, the web UI
  and the API say whether a secret is set, and show the last 4 characters of a secret that has
  16 or more. They show the headers of a destination by their names alone.
- **What a password or a token is, Postfly does not keep.** It keeps an Argon2id hash of the
  admin's password, and the SHA-256 of a sign-in and of an API key.
- **The log has no secrets and no bodies,** and names a source or a destination by its id, not
  by its slug or its URL.
- **The values of some headers are not shown,** such as `Authorization` and the signatures of
  the providers, on the screen or in an answer of the API
  ([Headers that are not shown](configuration.md#headers-that-are-not-shown)). This keeps them
  off the screen. It is no wall against the admin: an event is delivered with all of its
  headers.

## The encryption key

On its first start, Postfly makes a key and keeps it in the file `encryption.key`, in the volume
`postfly-data`. Or you give it one, in `POSTFLY_ENCRYPTION_KEY`, from your secret store.

- **Back the key up, apart from the database.** A backup of the database is no use without the
  key, and a backup alone does not give the secrets away.
  [Backup and upgrade](backup-and-upgrade.md) has the commands.
- **A key that is lost cannot be made again.** Postfly then does not start, because the
  database was set up with another key. Everything but the secrets can be kept, and the secrets
  entered again: see [A key that is lost for good](configuration.md#a-key-that-is-lost-for-good).
- **Whoever has the key and the database can read the secrets.** Keep the key where your other
  secrets are, and not next to the backups of the database.

[Encryption key](configuration.md#encryption-key) has the rest: where Postfly looks for the key,
and what it does when the key does not fit the database.

## Where Postfly sends

A destination is a URL that the admin enters, and Postfly sends to it from inside your network.
A destination could so point at something that only Postfly can reach, such as the metadata
service of your cloud, which hands out credentials.

- **The addresses of the metadata services of the clouds are always blocked.**
- **Private addresses are allowed unless you say otherwise,** because a self-hosted Postfly
  usually delivers to services next to it. `POSTFLY_DESTINATIONS_ALLOW_PRIVATE=false` keeps
  Postfly on the public internet, and `POSTFLY_DESTINATIONS_ALLOWLIST` limits it to the hosts
  that you name.
- **Postfly checks the address of every attempt** that it sends, and sends to the address that
  it checked. It follows no redirect.

[Where Postfly may send](configuration.md#where-postfly-may-send) has the rules and the settings.

A destination can check that a request comes from Postfly: give it a signing secret, and every
request has the header `Postfly-Signature`
([Checking that a request comes from Postfly](deliveries.md#checking-that-a-request-comes-from-postfly)).

## The admin

- **Whoever opens a new Postfly first creates the admin account.** On a Postfly that others can
  reach, set the account with `POSTFLY_ADMIN_EMAIL` and `POSTFLY_ADMIN_PASSWORD` before its
  first start ([The admin account](configuration.md#the-admin-account)).
- **A sign-in is a cookie** that no script of a page can read, that a browser does not send
  with a request that another site makes, and that is sent over HTTPS only when Postfly is
  reached over HTTPS. A request that changes something needs the CSRF token as well.
- **Postfly stops someone who tries one password after another,** by the address and by the
  email address ([Too many failed sign-ins](configuration.md#too-many-failed-sign-ins)).
- **An API key is shown once** and can be revoked. A key cannot create or revoke keys
  ([An API key](api.md#an-api-key)).

## Health checks and metrics

The health checks, `/actuator/health/liveness` and `/actuator/health/readiness`, are open to
anyone, and say no more than whether Postfly is up. The metrics, `/actuator/prometheus`, are
open only to the token in `POSTFLY_METRICS_TOKEN`, and closed while it is not set. Every other
URL under `/actuator/` is closed. See [Health checks](configuration.md#health-checks) and
[Metrics](configuration.md#metrics).

## Reporting a vulnerability

Report a vulnerability privately, as
[SECURITY.md](https://github.com/postflyhq/postfly/blob/main/SECURITY.md) says, and not in an
issue. It also says what counts as one.
