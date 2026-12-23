---
title: Quickstart
description: Start Postfly with Docker Compose, then receive a webhook and deliver it, in about ten
  minutes.
---

# Quickstart

This guide starts Postfly on your computer, receives a webhook that is signed as GitHub signs
one, and delivers it. It takes about ten minutes. You need Docker with Compose, and no other
program: there is no file to edit.

## Start Postfly

In an empty folder:

```sh
curl -fsSLO https://raw.githubusercontent.com/postflyhq/postfly/main/deploy/compose.yml
docker compose up -d
```

The first command downloads the Compose file, `compose.yml`. The second starts Postfly and its
PostgreSQL database, each in a container of its own. Postfly takes requests once
`docker compose ps` shows it as `healthy`, usually in less than a minute.

On its first start, Postfly makes the key that it encrypts the stored secrets with, and keeps it
in the volume `postfly-data`. Back the key up together with the database: without it, the
secrets in the database cannot be read. [Backup and upgrade](backup-and-upgrade.md) has the
commands.

## Create the admin account

Open <http://localhost:8080>. A new Postfly has no admin yet and shows the page **Create the
admin account**. Enter an email address and a password of at least 12 characters, and click
**Create account**.

Whoever creates the account first is the admin. On a Postfly that others can reach, set the
account in the settings instead, so that it is yours from the start: see
[The admin account](configuration.md#the-admin-account).

## Create a source

A source is a URL that receives webhooks. It checks that each one comes from the sender that it
expects, and stores it.

1. Make a secret, the one that the sender signs its webhooks with. Any long random text will do:

   ```sh
   openssl rand -hex 32
   ```

2. Open **Sources** and click **New source**.
3. Name it `GitHub`, choose the verifier **GitHub**, and paste the secret into **Secret**. Leave
   the slug empty: Postfly makes one that cannot be guessed.
4. Click **Create source**.

The page of the source shows its URL under **Where to send webhooks**, such as
`http://localhost:8080/in/` and the slug.

## Create a destination

A destination is a URL that Postfly delivers events to, usually that of your app. For this first
try, Postfly delivers to itself, so that nothing else has to run.

1. Create a second source as above, named `Received`, with the verifier **None**. It needs no
   secret, and stores every request that it gets.
2. Open **Destinations** and click **New destination**.
3. Name it `Received`. For its URL, take the URL of the source `Received` and write
   `http://postfly:8080` in the place of `http://localhost:8080`.
4. Click **Create destination**.

Postfly sends from inside its container. There, `localhost` is the container itself, and
`postfly` is the name of the Postfly container in the network of the Compose file.

## Connect them

A connection sends the events of a source to a destination.

1. Open **Connections** and click **New connection**.
2. Choose the source `GitHub` and the destination `Received`.
3. Click **Create connection**.

## Send a webhook

The page of the source `GitHub` has a command under **Send a test request**, which sends a
webhook signed as GitHub signs one.

1. Copy the command, and put your secret into its first line, in the place of
   `the secret of this source`.
2. Run it in a terminal. Postfly answers with the id of the event that it stored:
   `{"id":"..."}`.

Open **Events**. The webhook is there twice: as it came in at the source `GitHub`, and as Postfly
delivered it to the source `Received`, with the same body. The page of the first one shows its
delivery, which succeeded.

Run the command again with another secret in its first line. Postfly refuses the webhook with
`401` and the error `signature_invalid`, and stores nothing: a webhook that is not signed with
the secret of the source does not get in.

## Point GitHub at it

GitHub sends its webhooks from the internet, so it needs an address of Postfly that the internet
reaches. Run Postfly on a server with a domain name, behind a reverse proxy that has HTTPS,
and set [`POSTFLY_PUBLIC_URL`](configuration.md#the-public-url) to that address. The web UI then
shows the URLs of the sources with it. [HTTPS with Caddy](security.md#https-with-caddy) does
both, with two more files next to `compose.yml`.

Settings go in a file named `.env` next to `compose.yml`, one `NAME=value` on a line, and
`docker compose up -d` starts Postfly again with them. [Configuration](configuration.md) has
all of them.

[Providers](providers.md) says what to enter at GitHub and at Stripe, and how to try Stripe's
webhooks on your computer.

## Deliver to your app

The URL of a destination is the address of your app as Postfly reaches it, from inside its
container:

- An app in a container of the same Compose project: the name of its service, such as
  `http://billing:8080/webhooks`.
- An app on a server: its URL, such as `https://app.example.com/webhooks`.
- An app on your computer, outside Docker: `http://host.docker.internal:3000/webhooks`, with
  Docker Desktop. With Docker on Linux, give the Postfly container that name first, in a file
  named `compose.override.yml` next to `compose.yml`, which Compose reads by itself. The app has
  to listen on every address of the computer, `0.0.0.0`, and not only on `127.0.0.1`.

  ```yaml
  services:
    postfly:
      extra_hosts:
        - "host.docker.internal:host-gateway"
  ```

Postfly sends to private addresses such as these unless you tell it not to:
[Where Postfly may send](configuration.md#where-postfly-may-send) has the rules.
[Deliveries](deliveries.md) says what your app gets and how it checks that a request comes from
Postfly. [Filters](filters.md) pick the events that a connection sends, and [Retries](retries.md)
say what happens when your app does not answer.

## Without Compose

If you run PostgreSQL already, Postfly is one container. It needs PostgreSQL 18 or newer, an
empty database, and a user that may create tables in it:

```sh
docker run -d --name postfly --restart unless-stopped --stop-timeout 70 -p 8080:8080 \
  -e POSTFLY_DATABASE_URL=jdbc:postgresql://db.example.com:5432/postfly \
  -e POSTFLY_DATABASE_USERNAME=postfly \
  -e POSTFLY_DATABASE_PASSWORD='the password of the user' \
  -v postfly-data:/data \
  ghcr.io/postflyhq/postfly:latest
```

`db.example.com` stands for the host of your database, as the container reaches it: there too,
`localhost` is the container itself. The volume `postfly-data` keeps the encryption key, and
needs a backup as much as the database does. When it stops, Postfly waits up to 30 seconds for
the deliveries that are being sent, and then for the requests that it answers, so
`--stop-timeout` gives it more time than the 10 seconds after which Docker would kill it.

## Stop it

`docker compose down`, in the folder of `compose.yml`, stops Postfly and its database. The
volumes stay, with the events, the settings and the encryption key, and `docker compose up -d`
starts again where it stopped.

`docker compose down --volumes` deletes them as well. Postfly then starts as a new one, without
an admin. [Backup and upgrade](backup-and-upgrade.md) says how to keep what Postfly has, and how
to move to a new version.
