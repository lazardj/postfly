---
title: Configuration
description: Every setting of Postfly and its default, with the public URL, a reverse proxy, the
  database, the encryption key, health checks, metrics and the log.
---

# Configuration

Postfly is configured with environment variables, and starts without any of them. With Docker
Compose, put them in a file named `.env` next to the Compose file, one `NAME=value` per line.
In a checkout of the repository that is `deploy/.env`.

| Variable | Default | Purpose |
|---|---|---|
| `POSTFLY_ENCRYPTION_KEY` | none | Key for encrypting stored secrets. Without it, Postfly makes one and keeps it in a file. See below. |
| `POSTFLY_DATA_DIR` | `./data`, and `/data` in the image | Folder in which Postfly keeps that file. See below. |
| `POSTFLY_DATABASE_URL` | `jdbc:postgresql://localhost:5432/postfly` | JDBC URL of the PostgreSQL database. |
| `POSTFLY_DATABASE_USERNAME` | `postfly` | Database user. |
| `POSTFLY_DATABASE_PASSWORD` | `postfly` | Database password. |
| `POSTFLY_ADMIN_EMAIL` | none | Email address of the admin account that Postfly creates when it starts. See below. |
| `POSTFLY_ADMIN_PASSWORD` | none | Password of that account. See below. |
| `POSTFLY_ADMIN_PASSWORD_RESET` | `false` | With `true`, the next start gives the admin the password above. See below. |
| `POSTFLY_PUBLIC_URL` | `http://localhost:8080` | Address at which Postfly is reached from outside. See below. |
| `POSTFLY_TRUSTED_PROXIES` | empty | Addresses of the reverse proxies in front of Postfly. See below. |
| `POSTFLY_INGEST_MAX_BODY_BYTES` | `1048576` (1 MiB) | Largest webhook body that is accepted, in bytes. See below. |
| `POSTFLY_REDACTED_HEADERS` | see below | Headers whose values the API and the web UI do not show. See below. |
| `POSTFLY_WORKER_CONCURRENCY` | `64` | How many deliveries one instance sends at once, at most. See below. |
| `POSTFLY_WORKER_POLL_INTERVAL_MS` | `500` | How often the delivery worker looks for deliveries that are due, in milliseconds. See below. |
| `POSTFLY_WORKER_ENABLED` | `true` | Whether this instance sends deliveries. See below. |
| `POSTFLY_RETENTION_DAYS` | `90` | How many days Postfly keeps an event. Older events are deleted. See below. |
| `POSTFLY_RETENTION_TIME` | `03:00` | Time of day, in UTC, at which the older events are deleted, every day. See below. |
| `POSTFLY_DESTINATIONS_ALLOW_PRIVATE` | `true` | Whether Postfly sends to addresses that are not on the public internet. See below. |
| `POSTFLY_DESTINATIONS_ALLOWLIST` | empty | If set, the only hosts and addresses that Postfly sends to. See below. |
| `POSTFLY_METRICS_TOKEN` | empty | Token with which Prometheus reads the metrics. Without it, they are closed. See below. |
| `POSTFLY_LOG_FORMAT` | `text` | Form of the log: `text`, or `json` for a JSON object on each line. See below. |

Postfly needs PostgreSQL 18 or newer. It creates and updates its tables itself on startup.

Sources, destinations and connections are no settings. They are created through
[the API](api.md).

The Compose file, `deploy/compose.yml`, sets the database URL and user for you. There,
`POSTFLY_DATABASE_PASSWORD` is also the password the database container is created with, so
choose it before the first start. Left out, it is `postfly`: the database of the Compose file
is reachable from the Postfly container only.

## The admin account

Postfly has one user, the admin. To have the account created when Postfly starts, set its
email address and its password:

```
POSTFLY_ADMIN_EMAIL=admin@example.com
POSTFLY_ADMIN_PASSWORD='a long password of your own'
```

- The email address is what the admin signs in with. Postfly sends no email to it. Upper and
  lower case make no difference.
- The password has 12 to 128 characters. Every character that can be typed is allowed, spaces
  too.
- In the `.env` file, put the password in single quotes, as above. Without them, Docker Compose
  replaces a `$` and what follows it, and ends the value at a ` #`.
- The account exists before Postfly answers its first request.

Postfly creates the account only if no user exists yet. After that the two variables do
nothing, and you can remove them. Changing `POSTFLY_ADMIN_PASSWORD` later does not change the
password. Postfly does not store the password itself, only an Argon2id hash of it.

Set both variables or neither. With only one of them, or with a value that cannot be used,
Postfly does not start and says why.

### Without the two variables

A new instance then has no admin. Whoever reaches it first creates the account, on the setup
page of the web UI, and is the admin from then on.

**Anyone who can reach a new instance can do that.** For an instance on your own machine that is
fine. For one that others can reach, above all one on the internet, set the two variables
instead: the account is then yours before Postfly answers anyone.

While an instance has no admin, its log says so at every start. Once the account exists, the
setup is over and cannot be repeated.

### Signing in

The admin signs in on the web UI, with the email address and the password. A sign-in lasts 30
days. It ends earlier if nobody uses it for 7 days, and when the admin signs out. After that
the web UI asks for the password again.

Every browser has a sign-in of its own. Signing out in one browser leaves the others signed
in. A new password ends all of them (see [A forgotten password](#a-forgotten-password)).

Postfly keeps sign-ins in its database, not in memory. A restart or an update signs nobody
out, and if several instances share one database, a sign-in counts at each of them.

### Too many failed sign-ins

Postfly stops someone who tries one password after another. It counts the sign-ins that
failed in the last 15 minutes:

- After 10 from one address, it refuses further sign-ins from that address.
- After 20 for one email address, from wherever they came, it refuses further sign-ins for
  that email address.

A sign-in that is refused is refused whatever its password, the right one too. The answer
says how long to wait. A failed sign-in counts for 15 minutes and then no more, so waiting is
all it takes. A sign-in that succeeds does not count, and whoever is signed in stays signed in.

- "One address" is one IPv4 address. With IPv6 it is one network of the size that an internet
  provider gives to one customer (a `/64`).
- Behind a reverse proxy, set `POSTFLY_TRUSTED_PROXIES`
  (see [Behind a reverse proxy](#behind-a-reverse-proxy)). Without it, every sign-in comes
  from the address of the proxy, and everyone shares the 10 sign-ins of that one address.
- Postfly's log says when an address or an email address has used up its sign-ins. It names
  the address, and never the email address.
- The count is in the database. It holds at every instance and after a restart.

Someone who fails on purpose, from several addresses, can keep the admin's email address
closed in this way. The lasting answer is to let only those reach the web UI who should: only
the URLs for webhooks (`/in/...`) have to be open to the internet. To let the admin in at
once, delete what Postfly has counted. With the Compose file in `deploy/`:

```sh
docker compose -f deploy/compose.yml exec postgres \
  psql -U postfly -c "DELETE FROM sign_in_attempts"
```

### A forgotten password

Postfly sends no email, so it cannot send a link to reset a password. Whoever can change
Postfly's settings can set a new password instead:

1. Set `POSTFLY_ADMIN_EMAIL` to the admin's email address, `POSTFLY_ADMIN_PASSWORD` to the new
   password and `POSTFLY_ADMIN_PASSWORD_RESET` to `true`.
2. Restart Postfly. Its log says that the admin has the new password. Every browser that was
   signed in is signed out.
3. Remove `POSTFLY_ADMIN_PASSWORD_RESET` again. It is meant for one start. While it stays,
   every start sets this password again.

If no user has that email address, Postfly does not start and says so. To see the address that
the admin signs in with, ask the database. With the Compose file in `deploy/`:

```sh
docker compose -f deploy/compose.yml exec postgres \
  psql -U postfly -c "SELECT email FROM users"
```

## The public URL

`POSTFLY_PUBLIC_URL` is the address at which Postfly is reached from outside, the one that the
senders of your webhooks use:

```
POSTFLY_PUBLIC_URL=https://postfly.example.com
```

Postfly cannot know this address by itself: behind a reverse proxy, a request arrives at
another address than the one that its sender used. The web UI shows the URL of a source with
it, which is this address, `/in/` and the slug of the source, and the API answers it at
`GET /api/instance` (see [The instance](api.md#the-instance)).

- The address starts with `http://` or `https://`. It can have a port, and a path if your
  proxy puts Postfly below one. A slash at its end is left out.
- It has no user name, no password, no query string and no fragment. With an address that
  cannot be used, Postfly does not start and says why.
- Postfly only shows the address. It sends nothing to it and holds no request against it, so
  a wrong one breaks nothing but the URLs that are shown.

## Behind a reverse proxy

Postfly speaks HTTP. To reach it over HTTPS, put a reverse proxy such as Caddy or nginx in
front of it. Postfly then gets every request from the proxy, and cannot see by itself who sent
it or that it came over HTTPS. The proxy says so in two headers: `X-Forwarded-For` and
`X-Forwarded-Proto`.

Anyone can send these headers, so Postfly believes them only from the proxies that you name.
`POSTFLY_TRUSTED_PROXIES` is the list of their addresses, with commas between the entries.
While it is empty, Postfly believes these headers from nobody.

| Entry | What it names |
|---|---|
| `127.0.0.1` | That IP address |
| `172.16.0.0/12` | Every address in the block |
| `fd00::/8` | The same, for IPv6 |

```sh
POSTFLY_TRUSTED_PROXIES=127.0.0.1,::1
```

- For a proxy on the same machine as Postfly, name `127.0.0.1` and `::1`, as above.
- For a proxy in another container, name the address block of the Docker network that the two
  share. `docker network inspect` shows it as `Subnet`.
- An entry is an address, not a host name such as `caddy`: Postfly goes by the address that a
  request comes from.
- Name your proxies and nothing else. Whoever can send a request from a listed address can
  make Postfly believe that it came from any address, and over HTTPS.

Postfly does not start with an entry that it cannot use, and says which one it is:

```text
POSTFLY_TRUSTED_PROXIES has an entry that cannot be used: "caddy".
```

### What Postfly believes

The setting counts for requests to the API (`/api/...`), which is what the web UI talks to,
and only for those that come from a listed proxy.

- **`X-Forwarded-Proto`.** If it says `https`, the request counts as one that came over HTTPS.
  The cookies that Postfly sets are then marked `Secure`, and the browser sends them over
  HTTPS only. Without the setting, signing in works as well, but the cookies of a Postfly
  behind an HTTPS proxy are not `Secure`.
- **`X-Forwarded-For`.** The address in it counts as the address that the request came from.
  Every proxy adds the address it got the request from at the end of this header. Postfly
  reads it from the end and takes the first address that is not one of your proxies. What
  stands before that address is what the sender wrote itself, and is not believed. With
  several proxies in a row, name all of them.

The proxy has to send both headers. Caddy does so without being told. nginx needs two lines:

```nginx
proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
proxy_set_header X-Forwarded-Proto $scheme;
```

Postfly does not send the `Strict-Transport-Security` header, which binds a browser to HTTPS
for a long time. Set it in the proxy if you want it.

### Webhooks keep their headers

None of this touches a webhook. Postfly stores it with the headers that it came with,
`X-Forwarded-For` and the others included, whatever the setting says, and passes them on to
the destinations ([Deliveries](deliveries.md#the-headers)).

## The database

Postfly turns off PostgreSQL's JIT compiler for its own connections. Its statements are short,
and compiling one of them takes longer than running it. This changes nothing for other users
of the same database server.

On a PostgreSQL server of your own, set `autovacuum_naptime` to `10s` if Postfly delivers
several hundred events a second. The deliveries wait in a table that changes all the time, and
PostgreSQL has to vacuum such a table to keep it fast. By default it looks once a minute
whether that is needed, and under a steady load deliveries get slower from one look to the
next. The database of the Compose file in `deploy/` has this setting.

## Webhook body size

`POSTFLY_INGEST_MAX_BODY_BYTES` limits the body of a webhook request. A request with a larger
body gets a `413` response and is not stored. The log says so, with the id of the source, and
the [metrics](#metrics) count it as rejected. The limit counts the bytes of the body only, not
the headers or the URL.

Postfly stores every body in the database, so raise the limit only as far as your providers
need. Most webhooks are far below the default of 1 MiB, but a provider may send more: GitHub,
for example, sends payloads of up to 25 MB.

The setting is for webhooks only. A request to the API (`/api/...`), which is what the web UI
talks to, can have a body of up to 1 MiB, and that limit is fixed.

## Headers that are not shown

Postfly stores a webhook with all of its headers and sends them on to the destinations as they
came. Some headers carry a token, a cookie or a signature. The API, and with it the web UI,
shows such a header by its name and leaves its value out, so that the value is not on a
screen, in a screenshot or in the log of a program that reads the API. The same goes for the
headers of the answer that a destination gave to a delivery.

`POSTFLY_REDACTED_HEADERS` is the list of these headers: their names, with commas between
them. Upper and lower case make no difference. Without the variable, these are the headers:

| Header | What it carries |
|---|---|
| `Authorization` | A password or a token |
| `Proxy-Authorization` | The same, for a proxy |
| `Cookie` | The cookies of a session |
| `Set-Cookie` | The same, in the answer of a destination |
| `X-Hub-Signature` | The signature of a GitHub webhook, as GitHub signed before |
| `X-Hub-Signature-256` | The signature of a GitHub webhook |
| `Stripe-Signature` | The signature of a Stripe webhook |
| `Postfly-Signature` | The signature that Postfly adds to a delivery |

```sh
POSTFLY_REDACTED_HEADERS=Authorization,Cookie,X-Api-Key
```

- The variable replaces the list. It does not add to it: with the line above, the value of
  `Set-Cookie` is shown. Name every header whose value is to stay out.
- The header in which a source checks its signature needs no entry. Its value is left out for
  the events of that source, whatever the list has: `X-Hub-Signature-256` and
  `X-Hub-Signature` for a `github` source, `Stripe-Signature` for a `stripe` source, and for an
  `hmac` source the header that its options name, such as `X-My-Signature`. On an event of
  another source, a header of that name is shown unless the list has it.
- This goes by the options that a source has now. After the header of an `hmac` source was
  changed, the events that came before are shown with the value of the old header. Put the
  old header on the list if those values are to stay out.
- Set to nothing (`POSTFLY_REDACTED_HEADERS=`), the variable has every value shown, the
  signatures too. Postfly says so in its log when it starts.
- A search for the value of a header finds its event, whether the value is shown or not.

Postfly does not start with an entry that cannot be the name of a header:

```text
POSTFLY_REDACTED_HEADERS has an entry that cannot be the name of a header.
```

This keeps the values out of sight. It does not keep them from the admin: whoever can create a
destination can have an event sent to it, with every header.

## The delivery worker

Every instance of Postfly has a worker that sends the deliveries that are due.
[Deliveries](deliveries.md#when-a-delivery-is-sent) says how it chooses them.

`POSTFLY_WORKER_CONCURRENCY` is the number of deliveries that an instance sends at the same
time, to all destinations together. Each destination has a limit of its own on top of that,
which is 5 unless you change it. A request that waits for a slow destination takes one of the
places until the destination answers or its timeout is over. Raise the number if deliveries
wait although the destinations could take more.

`POSTFLY_WORKER_POLL_INTERVAL_MS` is how long the worker waits before it looks at the queue
again. It is also the longest that a new event waits before its first attempt starts, as long
as there is room to send it. The worker does not wait for the interval when an attempt ends:
it looks at once for a delivery that can take the free place. A shorter interval means more
queries to the database while nothing is happening.

Both must be whole numbers, 1 or more. Postfly does not start otherwise.

`POSTFLY_WORKER_ENABLED=false` gives an instance that receives events and sends none. Its
events wait in the database for an instance that sends. If no instance sends, nothing is
delivered. Such an instance does not delete [old events](#old-events) either.

### Stopping Postfly

When Postfly is told to stop, the worker takes no more deliveries and waits until the
attempts that are under way have ended and are stored. It waits for 30 seconds at most. An
attempt that is not over by then is cut off. Postfly makes it again later, so its destination
may get that request twice. [Deliveries](deliveries.md#when-an-attempt-is-cut-off) says when.

Give Postfly the time to do this. Docker kills a container that is still running 10 seconds
after it was told to stop, unless it is told to wait longer. The Compose file in `deploy/`
sets `stop_grace_period` for that.

## Old events

Postfly keeps an event for `POSTFLY_RETENTION_DAYS` days after it arrived, 90 unless you change
it. Every day at `POSTFLY_RETENTION_TIME`, in UTC, it deletes the events that are older. An
event goes with its deliveries and their attempts: also a delivery that waits for its next
attempt or for a paused destination, and one that failed. Sources, destinations and
connections stay.

The events are deleted 1,000 at a time, the oldest first, each thousand in a transaction of
its own. Webhooks keep arriving and deliveries keep going meanwhile. An event that is being
replayed or retried at that moment is left for the next day.

The instances that send deliveries delete the events. One with `POSTFLY_WORKER_ENABLED=false`
does not. Several instances share the work. An instance that is not running at that time
deletes nothing that day, and the next day it deletes all that is old by then.

`POSTFLY_RETENTION_DAYS` must be a whole number, 1 or more. To keep events for long, set a
large number, such as 3650 for ten years. `POSTFLY_RETENTION_TIME` is hours and minutes, such
as `03:00` or `3:00`. Postfly does not start otherwise.

## Where Postfly may send

A destination is a URL that someone enters in Postfly. Postfly then sends requests to it from
inside your network, so a destination could point at something that only Postfly can reach.
Three rules limit that. Each rule is checked on its own, and a destination must pass all three.

Postfly judges a destination by its IP addresses. It looks a host name up and checks every
address that the name has. If one of them is blocked, the destination is blocked.

The check is made for every attempt to deliver, and the request goes to an address that was
checked. A host name that is given another address later is judged by that address then.
Postfly does not follow redirects, so a destination that is allowed cannot pass a request on
to one that is not.

A delivery to a blocked destination fails, and it is not tried again: the answer would be the
same. The delivery shows which rule it was.

### Addresses that are always blocked

Cloud providers serve instance metadata on these addresses, and that includes credentials for
your cloud account. Postfly never sends to them, whatever the settings say.

| Addresses | What is there |
|---|---|
| `169.254.0.0/16`, `fe80::/10` | Link-local addresses. `169.254.169.254` is the metadata address at AWS, Google Cloud, Azure and Oracle Cloud. |
| `fd00:ec2::/32` | AWS, over IPv6 |
| `fd20:ce::254` | Google Cloud, over IPv6 |
| `fd00:c1::a9fe:a9fe` | Oracle Cloud, over IPv6 |
| `100.100.100.200` | Alibaba Cloud |
| `168.63.129.16` | Azure: the platform services for virtual machines |

### Private addresses

`POSTFLY_DESTINATIONS_ALLOW_PRIVATE` says whether Postfly sends to addresses that are not on
the public internet. It is `true` unless you set it, because a self-hosted Postfly usually
delivers to services that run next to it, such as `http://billing:8080/hooks`.

Set it to `false` if Postfly should only reach the public internet, for example when the
people who add destinations must not reach the network that Postfly runs in. Postfly then
cannot send to other containers by their service names either, because those names have
private addresses.

| Addresses | What they are |
|---|---|
| `127.0.0.0/8`, `::1` | Loopback: the machine or container that Postfly runs on |
| `10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`, `fc00::/7`, `fec0::/10` | Private networks |
| `100.64.0.0/10` | Addresses that internet providers share between customers |
| `0.0.0.0/8`, `::` | "This host" |
| `224.0.0.0/4`, `ff00::/8` | Multicast |
| `192.0.0.0/24`, `192.0.2.0/24`, `192.88.99.0/24`, `198.18.0.0/15`, `198.51.100.0/24`, `203.0.113.0/24`, `240.0.0.0/4` | Reserved for documentation, tests and protocols |
| `64:ff9b:1::/48`, `100::/64`, `2001::/23`, `2001:db8::/32`, `3fff::/20`, `5f00::/16` | The same, for IPv6 |

An IPv6 address that stands for an IPv4 address, such as `::ffff:10.0.0.5`, is judged as that
IPv4 address.

### Allowlist

`POSTFLY_DESTINATIONS_ALLOWLIST` limits Postfly to the destinations that you name. It is a
list with commas between the entries. While it is empty, there is no such limit.

| Entry | What it allows |
|---|---|
| `hooks.example.com` | That host name |
| `*.example.com` | Every name under `example.com`, but not `example.com` itself |
| `192.0.2.7` | That IP address |
| `10.20.0.0/16` | Every address in the block |

An entry is a host or an address only, without `https://`, a port or a path. A destination is
on the list if its host name is, or if every one of its addresses is in a listed address or
block.

```sh
POSTFLY_DESTINATIONS_ALLOWLIST=hooks.example.com,*.internal.example.com,10.20.0.0/16
```

The list does not open anything that the other two rules block. With
`POSTFLY_DESTINATIONS_ALLOW_PRIVATE=false`, a listed host that has a private address stays
blocked.

Postfly does not start with an entry that it cannot use, and says which one it is:

```text
POSTFLY_DESTINATIONS_ALLOWLIST has an entry that cannot be used: "https://hooks.example.com".
```

## Encryption key

Postfly encrypts the secrets it stores in the database, such as webhook signing secrets and
the headers it sends to destinations. It needs no key from you: on its first start it makes one
and keeps it in the file `encryption.key` of its data folder.

When it starts, Postfly takes its key from the first of these that there is:

1. **`POSTFLY_ENCRYPTION_KEY`.** It must be the Base64 form of 32 random bytes, as
   `openssl rand -base64 32` prints it. A key that is set here is never written to a file.
2. **The file `encryption.key` in the data folder.** `POSTFLY_DATA_DIR` names the folder. By
   itself it is `data` in the folder that Postfly is started in.
3. **A new key**, for a database that was never set up with one. Postfly writes it to the file
   above, which only the user that Postfly runs as can read, and says so in its log.

The image has its data folder at `/data`, and the Compose file in `deploy/` mounts the volume
`postfly-data` there. So with the Compose file the key is in that volume, and Postfly starts
with no settings at all.

- **Back the key up.** Secrets encrypted with one key cannot be read with another. Copy
  `encryption.key` to a safe place, or keep the value of `POSTFLY_ENCRYPTION_KEY` in your
  secret store. The file has the key as one line of text, in the form that the variable takes,
  so a key can move from the one to the other. With the Compose file in `deploy/`, this copies
  the file out of the volume:

  ```sh
  docker compose -f deploy/compose.yml cp postfly:/data/encryption.key encryption.key
  ```

- **Back it up separately from the database.** A database backup is only useful together with
  the key, and keeping them apart means a leaked backup does not expose the secrets.
- **The data folder must still be there after a restart.** A container keeps its key only as
  long as it has a volume at `/data`: one that is started without, as with a plain
  `docker run`, loses the key when it is removed. The container that comes after it finds a
  database that was set up with a key, has none, and does not start.
- **Postfly must be able to write to the data folder.** In the image it runs as the user with
  the id `10001`. A new volume belongs to that user by itself. A folder of the host that is
  mounted at `/data` has to be writable for it.
- **Changing the key is not supported yet.**

Secrets are encrypted with AES-256-GCM. Each stored value is one version byte (`1`), a random
12-byte nonce, and then the ciphertext with its 16-byte authentication tag. The version byte is
authenticated as well, as additional authenticated data.

### A key that does not fit the database

A database remembers the key that it was set up with. It does not keep the key, but a check of
it (the HMAC-SHA256 of a fixed text with the key), from which the key cannot be worked out.
Postfly holds its key against that check at every start, and it does not start when:

- **The key is another one** than the database was set up with.
- **The key is gone.** The database was set up with a key, the variable is not set and the
  file is not there, for example because the volume with the data folder was lost or is not
  mounted. Postfly makes no new key then: it would start with it, and could read none of the
  secrets in the database.
- **The key cannot be used or kept.** The variable or the file has something that is no key,
  or Postfly cannot write to the data folder.

The log says which of these it is and what to do about it. For the first two, restore
`encryption.key` from your backup, or set `POSTFLY_ENCRYPTION_KEY` to the original key.

### Several instances

Instances that share a database share one key. Set `POSTFLY_ENCRYPTION_KEY` to the same key at
each of them, or give them all one data folder. An instance with another key does not start.

When new instances start at the same moment, one of them sets the database up. The others take
its key if they share its data folder, and do not start if they do not.

### A key that is lost for good

Without its key, nothing can read the secrets that were stored with it: the secrets of the
sources, and the headers and the signing secrets of the destinations. Everything else in the
database is as it was. To go on with a new key, stop Postfly and take the check away. With the
Compose file in `deploy/`:

```sh
docker compose -f deploy/compose.yml exec postgres \
  psql -U postfly -c "DELETE FROM instance_settings WHERE name = 'encryption_key_check'"
```

The next start sets the database up with the key that Postfly has then, or makes a new one.
After that, enter the secrets again: set the secret of each source, and for each destination
take the headers away with `"headers": null` and set them and the signing secret again.

## Health checks

Postfly answers two health checks, to anyone and without a sign-in. Each answers `200` with
`{"status":"UP"}`, or `503` with another status, and says nothing more.

| URL | Says whether |
|---|---|
| `/actuator/health/liveness` | Postfly runs. It does not ask the database. |
| `/actuator/health/readiness` | Postfly can take requests: it has started, and its database answers. |

Postfly sets its database up, or brings it up to date for a new version, while it starts. If
it cannot, it does not start. So a Postfly that is ready has a database that is up to date.

A Postfly whose database stops answering is not ready until the database answers again, and it
still runs: restarting it would not bring the database back. So restart Postfly when liveness
fails, and send it no requests while readiness fails. The Compose file in `deploy/` checks
readiness. `/actuator/health` asks what both of them ask, for a check that knows only that
address.

## Metrics

Postfly answers its metrics at `/actuator/prometheus`, in the text format of Prometheus. They
are closed until you set `POSTFLY_METRICS_TOKEN`. Then they are open to a request with that
token, and to nothing else: neither a sign-in nor an API key reads them.

The token is a random text that you make, as `openssl rand -hex 32` prints it. Keep it as a
secret. It must have 32 characters or more: letters, digits and punctuation, and no spaces.
Postfly does not start otherwise. It says in its log, when it starts, whether the metrics are
open. Postfly takes the token as it is. A token with a `$` goes in single quotes in the `.env`
file, as [the password of the admin](#the-admin-account) does.

Prometheus sends the token as a bearer token. Put it in a file of its own, and name the file
in the scrape config:

```yaml
scrape_configs:
  - job_name: postfly
    metrics_path: /actuator/prometheus
    authorization:
      credentials_file: /etc/prometheus/postfly-metrics-token
    static_configs:
      - targets: ["postfly:8080"]
```

Every instance answers for itself, so scrape each of them. The token opens nothing else of the
actuator.

| Metric | Labels | What it says |
|---|---|---|
| `postfly_events_received_total` | `source`, `result` | Webhooks that a source received, by what became of them. |
| `postfly_deliveries_total` | `state` | Deliveries that entered a state. |
| `postfly_delivery_duration_seconds` | none | How long the attempts took, a histogram. |
| `postfly_queue_due` | none | How many deliveries are due now. |
| `postfly_queue_oldest_due_seconds` | none | For how long the delivery that waited the longest has been due. |

- **`source` is the id of the source,** as the API and the log name it. It is never the slug:
  the slug is the address that the webhooks of the source go to. A webhook to a slug that
  has no source, or whose source is disabled, is not counted.
- **`result` is `accepted`, `duplicate` or `rejected`.** A duplicate is a webhook that the
  source had already. A rejected one did not pass the check of its signature, or had a body
  that was too large.
- **`state` is `pending`, `filtered`, `in_flight`, `retrying`, `succeeded` or `failed`.** A
  delivery is counted in a state when it enters it: when it is stored, as `pending`, or as
  `filtered` when the filter rules of its connection leave the event out; as `in_flight` when
  an attempt starts; and when the attempt ends, in the state that it leaves the delivery in.
  A replay and a retry store new deliveries, which are counted the same way. A delivery whose
  attempt was cut off is counted as `retrying` when it is taken back into the queue.
- **The counts are those of each instance since it started.** An instance counts what it did
  itself, so add the instances up: `sum(rate(postfly_deliveries_total{state="failed"}[5m]))`.
- **The histogram has the attempts that reached out to their destination,** from the request
  to the answer or the error. An attempt that Postfly did not send, because the address is
  one that it does not send to, is not in it. Its buckets go from 5 milliseconds to 60
  seconds, the longest timeout that a destination can have.
- **The queue is asked of the database at every scrape.** A delivery is due when it waits for
  an attempt, pending or retrying, and its time has come, at a destination that is not
  paused. Every instance answers for the whole queue, so take the largest of the instances
  and do not add them up: `max(postfly_queue_oldest_due_seconds)`. With nothing due, both are
  `0`. When the database does not answer, they are `NaN`.

A queue that grows, or a delivery that is due for long, means that the workers do not keep up
or that a destination takes them no faster: a destination has a limit on the requests under
way to it at the same time ([Deliveries](deliveries.md#when-a-delivery-is-sent)).

Spring Boot adds metrics of its own: of the JVM, of the process, of the connections to the
database (`hikaricp_`), of the log (`logback_events_total`) and of the requests that Postfly
answers (`http_server_requests_seconds`). A request is labelled by its route, such as
`/in/{slug}`, and not by its address.

## The log

Postfly writes its log to the standard output of its container. As Postfly comes, the log has
no secret, no body of a webhook and no token or signature that a webhook came with. It names a
source and a destination by their ids: a slug is the address that the webhooks of a source go
to, and a URL can have a token in it.

With `POSTFLY_LOG_FORMAT=json`, Postfly writes each entry of the log as a JSON object, on a line
of its own, from the first line on. The fields are those of the Elastic Common Schema (ECS), as
Spring Boot writes them, which tools that collect logs, such as Elasticsearch, Grafana Loki,
Datadog and Vector, read as they are. Here is the line of a webhook that was rejected, spread
over several lines so that it can be read:

```json
{
  "@timestamp": "2026-12-20T09:41:07.513297Z",
  "log": {"level": "INFO", "logger": "org.postfly.ingest.IngestService"},
  "process": {"pid": 1, "thread": {"name": "tomcat-handler-3"}},
  "service": {"name": "postfly", "version": "0.1.0"},
  "message": "A webhook was rejected (source id 0193f2a8-7c1e-7b4d-9a6f-3e2d1c0b9a87): The body is larger than 1048576 bytes.",
  "sourceId": "0193f2a8-7c1e-7b4d-9a6f-3e2d1c0b9a87",
  "ecs": {"version": "8.11"}
}
```

A line that is about a source, an event, a delivery or a destination has their ids as fields of
their own: `sourceId`, `eventId`, `deliveryId` and `destinationId`. A search for one
`deliveryId` finds every line of that delivery, and one for a `destinationId` every line of the
attempts to send to that destination.

- The lines of a webhook have its `sourceId`, and its `eventId` once the event is stored.
- The lines of an attempt to send a delivery have its `deliveryId`, `eventId`, `destinationId`
  and `sourceId`.
- The lines of a request of the API have the id in its URL: the `sourceId` of
  `/api/sources/{id}`, the `eventId` of `/api/events/{id}`, the `deliveryId` of
  `/api/deliveries/{id}` and the `destinationId` of `/api/destinations/{id}`. Those of a bulk
  retry have the `destinationId` of its body.

An entry with an error has it in `error.type`, `error.message` and `error.stack_trace`. The text
log, which is the default, has the same messages, and they name the ids that matter.

That holds for what Postfly writes itself. The libraries that it is built with can write much
more, and they do when their log level is turned up with the settings that Spring Boot has for
that, such as `LOGGING_LEVEL_ORG_APACHE_HC=DEBUG`. At the level `DEBUG`:

- The HTTP client (`org.apache.hc`) writes every request to a destination as it is sent: its
  headers, with the tokens of the destination and the signatures, and the body of the event.
- Spring's web layer (`org.springframework.web`) writes the URL of every request, and with it
  the slug of a source. It also writes the first 100 characters of every body that the API
  reads or answers with.

Leave these levels as they are on an instance that gets real webhooks. If you turn one up to
find a fault, treat the log as a secret for as long as it is kept, and turn the level down
again.
