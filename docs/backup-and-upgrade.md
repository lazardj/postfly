---
title: Backup and upgrade
description: What to back up, the database and the encryption key, how to restore them, and how to
  move to a new version of Postfly.
---

# Backup and upgrade

The commands in this guide are for the Compose file of the [Quickstart](quickstart.md), and are
run in its folder. On a PostgreSQL server of your own, back the database up as you back up its
other databases.

## What to back up

Two things, and the one is of no use without the other:

- **The database.** It has the sources, the destinations, the connections, every event with its
  deliveries, and the admin. The secrets in it are encrypted.
- **The encryption key.** Postfly made it on its first start, and keeps it in the file
  `encryption.key` in the volume `postfly-data`, unless you gave it one in
  `POSTFLY_ENCRYPTION_KEY`. Without the key, the secrets in the database cannot be read, and
  Postfly does not start on it.

Keep the two apart. A backup of the database by itself does not give the secrets away, and the
key by itself is no use either.

## Back up the key

The key does not change, so one backup is enough:

```sh
docker compose cp postfly:/data/encryption.key encryption.key
```

The file has the key as one line of text. Put it where you keep your other secrets, such as a
password manager or a secret store, and not next to the backups of the database.

You can also keep the key in your secret store and give it to Postfly as
`POSTFLY_ENCRYPTION_KEY`. Postfly then writes no file, and the backup of the key is the secret
store. The variable takes the line of the file as it is, so a key can move from the one to the
other. [Encryption key](configuration.md#encryption-key) has the rest.

## Back up the database

While Postfly runs:

```sh
docker compose exec -T postgres pg_dump -U postfly -d postfly --format=custom > postfly.dump
```

`pg_dump` copies the database as it was when the command started, while Postfly goes on taking
webhooks. What comes in after that is in the next backup, so run it as often as you can afford
to lose what came in between, such as from a cron job.

The backup has every webhook that Postfly kept, with its body, and the hash of the admin's
password. Keep it as safe as the database: the command above writes a file that every user of
the machine may read.

## Restore

On a new machine, or after the volumes were lost, put `compose.yml` and the two backups in a
folder, and in that folder:

1. Start the database by itself, and restore the backup into it:

   ```sh
   docker compose up -d --wait postgres
   docker compose exec -T postgres \
     pg_restore -U postfly -d postfly --no-owner --exit-on-error < postfly.dump
   ```

2. Give Postfly the key, in a file named `.env` next to `compose.yml`, which only you may read:

   ```sh
   echo "POSTFLY_ENCRYPTION_KEY=$(cat encryption.key)" >> .env
   chmod 600 .env
   ```

   If you keep the key in a secret store, give it to Postfly as you did before.

3. Start Postfly:

   ```sh
   docker compose up -d
   ```

Postfly holds the key against the database when it starts. With another key, or none, it does
not start, and its log says why: `docker compose logs postfly`
([A key that does not fit the database](configuration.md#a-key-that-does-not-fit-the-database)).

A delivery that was waiting or under way when the backup was made is sent again, also when it
reached its destination after the backup. A destination that remembers the `Idempotency-Key` of
what it handled does not handle it twice ([Deliveries](deliveries.md#handling-a-delivery-once)).

## Upgrade

1. Read the notes of the new version, in the
   [releases of the repository](https://github.com/postflyhq/postfly/releases).
2. Back up the database.
3. Pull the new image and start it:

   ```sh
   docker compose pull
   docker compose up -d
   ```

Postfly updates its tables itself when it starts, so the first start of a new version can take
a moment longer. The sign-ins and the deliveries go on where they were.

- **There is no way back but the backup.** An older version is not made for the tables of a
  newer one. To go back, restore the backup that you made before the upgrade.
- **Several instances that share a database:** stop all of them, and start them with the new
  version. Instances of two versions are not made to run together.
- **`docker compose pull` also brings the newest PostgreSQL 18.** The Compose file names the
  major version, so this is an update that needs nothing else. A new major version of
  PostgreSQL needs its data moved, and the notes of a version of Postfly say when it needs one.

### Staying on a version

The Compose file starts `ghcr.io/postflyhq/postfly:latest`, which is always the newest version.
To decide yourself when to move, name the version in `compose.override.yml` next to
`compose.yml`, which Compose reads by itself:

```yaml
services:
  postfly:
    image: ghcr.io/postflyhq/postfly:0.1.0
```

An upgrade is then a new version in that line, and the steps above.
