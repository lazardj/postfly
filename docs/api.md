---
title: The API
description: The API of Postfly, for the web UI and for programs with an API key. How to get in, the
  rules of every request, the errors and the fields.
---

# The API

Everything that Postfly can be asked and told goes through its API, under `/api/`. The web UI
uses nothing else, and a program can use the same API with an API key.

Webhooks do not go to the API. They go to the URL of a source, `/in/...`, which is open to
whoever sends them. The API is for the admin.

The API describes itself in [an OpenAPI document](#the-openapi-document), which has every URL
and every field. This guide says what the document does not: how to get in, the rules that
every request goes by, and what the fields mean.

## Getting in

There are two ways in: a sign-in, for a person in a browser, and an API key, for a program.

| | A sign-in | An API key |
|---|---|---|
| The request has | The cookie `postfly_session` | The header `Authorization: Bearer pf_...` |
| A request that changes something needs | [The CSRF token](#the-csrf-token) too | Nothing else |
| It ends | After 30 days, after 7 days without a request, or with a sign-out | When the key is revoked |
| It can manage the API keys | Yes | No |

A request with neither is answered with `401`. Four URLs are open, because they are the way to
a sign-in: `/api/auth/session`, `/api/auth/login`, `/api/auth/logout` and `/api/auth/setup`.

### An API key

```sh
curl -H 'Authorization: Bearer pf_...' http://localhost:8080/api/sources
```

- **A key is shown once.** It is `pf_` and 43 letters and digits. The answer to the request
  that creates a key has it, and no other answer ever does: Postfly keeps a hash of the key
  and its first characters (`prefix`), to tell the keys in the list apart. A key that is lost
  cannot be shown again. Revoke it and create another one.
- **A request with a key is answered by its key alone.** A cookie that comes with it counts
  for nothing. A key that is wrong or revoked is answered with `401`, whatever the request
  asks for.
- **A key can do what the admin can do, except manage keys.** `/api/api-keys` takes a sign-in
  and answers a key with `403`. A key that could create keys would outlive its own revocation.
- **A revoked key lets nobody in from the next request on**, at every instance of Postfly. It
  stays in the list, with the time it was revoked at (`revokedAt`).
- **`lastUsedAt` says when a key was last used**, to the minute: Postfly notes the use of a
  key once a minute at most.

| Request | What it does |
|---|---|
| `GET /api/api-keys` | Lists every key, the newest first, the revoked ones too. |
| `POST /api/api-keys` | Creates a key. The body names it: `{"name": "deploy script"}`. The answer has the `key`. |
| `DELETE /api/api-keys/{id}` | Revokes a key. Revoking a key twice is fine. |

### The first key

A key is created by the admin who is signed in. In the web UI, that is **Settings**, where
the keys are listed and revoked too. From a terminal, it takes a sign-in with `curl`:

```sh
POSTFLY=http://localhost:8080

# 1. Ask who is signed in. The answer sets the cookie with the CSRF token.
curl -s -o /dev/null -c cookies.txt $POSTFLY/api/auth/session
token() { awk '$6 == "XSRF-TOKEN" { print $7 }' cookies.txt; }

# 2. Sign in. The answer sets the cookie of the sign-in, and a new CSRF token.
curl -s -b cookies.txt -c cookies.txt -H "X-XSRF-TOKEN: $(token)" \
  -H 'Content-Type: application/json' \
  -d '{"email": "admin@example.com", "password": "the password of the admin"}' \
  $POSTFLY/api/auth/login

# 3. Create the key. The answer shows it, this once.
curl -s -b cookies.txt -H "X-XSRF-TOKEN: $(token)" \
  -H 'Content-Type: application/json' \
  -d '{"name": "deploy script"}' \
  $POSTFLY/api/api-keys

# 4. Sign out, and delete the cookies.
curl -s -b cookies.txt -H "X-XSRF-TOKEN: $(token)" -X POST $POSTFLY/api/auth/logout
rm cookies.txt
```

### A sign-in

| Request | What it does |
|---|---|
| `GET /api/auth/session` | Says who is signed in (`user`, or `null` for nobody), and whether the instance still has no admin (`setupRequired`). |
| `POST /api/auth/login` | Signs in. The body is `{"email": "...", "password": "..."}`. |
| `POST /api/auth/logout` | Ends this sign-in. The sign-ins of other browsers stay. |
| `POST /api/auth/setup` | Creates the admin of a new instance and signs in. The body is that of a sign-in. |

- **A sign-in is a cookie**, `postfly_session`. No script can read it (`HttpOnly`), the browser
  does not send it with the requests of another site (`SameSite=Lax`), and over HTTPS it is
  sent over HTTPS only (`Secure`). Behind a reverse proxy, that takes
  [`POSTFLY_TRUSTED_PROXIES`](configuration.md#behind-a-reverse-proxy).
- **A sign-in that fails does not say why.** A wrong password and an email address that nobody
  has are answered the same, with `401`.
- **Too many failed sign-ins are answered with `429`**, see
  [Too many failed sign-ins](configuration.md#too-many-failed-sign-ins). The header
  `Retry-After` and `details.retryAfterSeconds` of the answer say how long to wait, in seconds.
- **The setup works once.** While an instance has no admin, anyone who reaches it can create
  the account, see [Without the two variables](configuration.md#without-the-two-variables).
  Once there is one, the setup is answered with `409`.

### The CSRF token

A request that changes something (`POST`, `PATCH`, `DELETE`) and has no API key must show that
it comes from a page of Postfly and not from another site. It does that with the CSRF token:

1. The API sets the cookie `XSRF-TOKEN` with its answer to whoever does not have one.
2. The request sends the value of that cookie back in the header `X-XSRF-TOKEN`.

A page of another site can make a browser send a request to Postfly, with the cookies, but it
cannot read a cookie of Postfly, so it cannot set the header.

- A request without the header, or with another value than the cookie has, is answered with
  `403`. That goes for the sign-in, the sign-out and the setup too.
- A sign-in and a sign-out replace the token. Read the cookie when a request is sent, and do
  not keep its value.
- A request with an API key needs no token: no browser adds a key to a request by itself.

## Requests

- **A body is JSON**, in UTF-8, sent with `Content-Type: application/json`. Anything else is
  answered with `415`. A body of more than 1 MiB is answered with `413`.
- **A field that the URL does not take is refused.** So a field with a misspelled name is not
  answered as if it had worked. The answer names the field.
- **No value is turned into another kind.** `"5"` is no number and `5` is no text, `"true"` is
  not `true`.
- **A new thing gets a default for every field that the request leaves out** or sends as
  `null`. The tables below have the defaults.
- **A change (`PATCH`) changes the fields that it names** and leaves the others as they are.
  `null` takes away what a thing can be without, such as a secret, and is refused for the
  rest.
- **A setting that is an object or a list is replaced as a whole**: the options of a verifier,
  the filter rules, the retry policy. What the new one leaves out gets its default, not what
  was there before. The headers of a destination are the one exception, see
  [Destinations](#destinations).
- **A URL that takes no body refuses one that has fields**, such as `/pause` or `/retry`.
- **A query parameter that the URL does not take is refused**, and so is one that is there
  twice. So a misspelled parameter is not answered with a list that looks narrowed. A query
  string that cannot be read, such as `?q=%zz`, is refused too.
- **An id is a UUID.** An id in the URL that cannot be one is answered with `404`, like the id
  of nothing.
- **A time is written with its time zone**, as ISO 8601 has it: `2026-01-31T12:00:00Z` or
  `2026-01-31T13:00:00+01:00`. The times in an answer are in UTC.

## Answers

| Status | Meaning |
|---|---|
| `200` | The answer has what was asked for, or the thing as it is after the change. |
| `201` | The thing was created. The answer has it. |
| `204` | Done, and there is nothing to say: after a deletion or a sign-out. |

- **Every field of an answer is always there.** One that has no value is `null`.
- **A list is an object with the list in `items`.**
- **The list of events comes a page at a time**, see [Events](#events). The other lists are
  whole.

## Errors

Every error of the API has one form:

```json
{
  "error": {
    "code": "invalid_input",
    "message": "A slug has 3 to 64 characters: lowercase letters, digits and hyphens.",
    "details": {"field": "slug"}
  }
}
```

- **`code`** names the kind of error, for a program. It stays the same from release to release.
- **`message`** says what is wrong, for a person. It is safe to show: it never has a secret
  or a value that the request sent.
- **`details`** has what else a program can use. It is always an object, and empty when there
  is nothing to add.

| Status | Code | When |
|---|---|---|
| `400` | `invalid_input` | A value cannot be used. If it is the value of one field or of one query parameter, `details.field` names it. |
| `400` | `invalid_body` | The body is missing, or it cannot be read as what the URL takes: it is no JSON, or no JSON object. |
| `401` | `unauthenticated` | The request has no sign-in and no API key. |
| `401` | `invalid_api_key` | The API key is wrong, or it was revoked. |
| `401` | `invalid_credentials` | A sign-in with a wrong email address or a wrong password. |
| `403` | `csrf_token_invalid` | The request has no [CSRF token](#the-csrf-token), or not the one of its cookie. |
| `403` | `forbidden` | The request has an API key, and asks for what takes a sign-in. |
| `404` | `not_found` | The API has nothing at this URL, or nothing with this id. |
| `405` | `method_not_allowed` | The URL does not take requests with this method. |
| `406` | `not_acceptable` | The request asks for an answer that is no JSON (`Accept`). |
| `409` | `setup_done` | A setup of an instance that has its admin. |
| `409` | `slug_taken` | Another source has this slug. `details.field` is `slug`. |
| `409` | `destination_in_use` | A destination that a connection uses cannot be deleted. Delete its connections first. |
| `409` | `headers_unreadable` | The headers of a destination cannot be changed one by one, because they were stored with another encryption key. Take them all away with `null` and set them again. |
| `409` | `no_enabled_connection` | A replay of an event whose source has no enabled connection. |
| `409` | `delivery_not_failed` | A retry of a delivery that did not fail. |
| `409` | `delivery_already_repeated` | A retry of a delivery that was sent again already. |
| `413` | `body_too_large` | The body has more than 1 MiB. |
| `415` | `unsupported_media_type` | The body is not sent as JSON (`Content-Type`). |
| `429` | `too_many_sign_in_attempts` | Too many sign-ins have failed. `details.retryAfterSeconds` says how long to wait. |
| `500` | `internal_error` | Postfly failed. Its log says how. The answer does not. |

A request that the server cannot read at all, such as one with a URL of more than 8,000
characters, is answered before the API sees it, and not in this form.

## Sources

A source is where the webhooks of one sender come in: at `/in/` and the slug of the source,
for example `https://postfly.example.com/in/shop-orders`.

| Request | What it does |
|---|---|
| `GET /api/sources` | Lists the sources, the oldest first. |
| `POST /api/sources` | Creates a source. |
| `GET /api/sources/{id}` | Shows one source. |
| `PATCH /api/sources/{id}` | Changes a source. |
| `DELETE /api/sources/{id}` | Deletes a source, with its connections, its events and their deliveries. |
| `POST /api/sources/{id}/rotate-secret` | Gives the source a new secret that Postfly makes. The answer shows it (`secret`), this once. |

### The fields of a source

| Field | Default | Meaning |
|---|---|---|
| `name` | none, required | What the source is called. Up to 100 characters, on one line. |
| `verifier` | none, required | How a webhook is checked: `none`, `hmac`, `github` or `stripe`. See [Verifiers](#verifiers). |
| `slug` | a random one | The end of the URL: 3 to 64 lowercase letters, digits and hyphens. No two sources have the same one. |
| `verifierConfig` | `{}` | The options of the verifier. See [Verifiers](#verifiers). |
| `secret` | none | The secret that the sender signs its webhooks with. Up to 1,000 characters. |
| `dedupeMode` | `provider_id` | How a webhook that is sent twice is recognized. See [Dedupe modes](#dedupe-modes). |
| `dedupeHeader` | none | The header for the dedupe mode `header`. |
| `enabled` | `true` | A source that is not enabled answers its webhooks with `404` and stores nothing. |

- **The slug is all that protects a source with the verifier `none`.** Whoever knows the URL
  can send to it. Leave the slug to Postfly, which makes one that cannot be guessed, or use a
  verifier.
- **No answer shows the secret.** `secretSet` says whether the source has one, and
  `secretHint` has its last 4 characters, to recognize it by. A secret of fewer than 16
  characters shows nothing.
- **A change to another verifier starts with no options**, unless it names them. The secret
  stays.
- **A change to another dedupe mode takes the dedupe header away.**

### Verifiers

| Verifier | What it checks | Options |
|---|---|---|
| `none` | Nothing. Every request is stored. | None |
| `github` | The signature in `X-Hub-Signature-256`, as GitHub signs. | None |
| `stripe` | The signature and the timestamp in `Stripe-Signature`, as Stripe signs. | `toleranceSeconds`: how many seconds the timestamp may be from the current time. `300` by itself. |
| `hmac` | An HMAC of the body, in a header of your choosing. | See [below](#the-options-of-the-hmac-verifier). |

A webhook whose signature is missing or wrong is answered with `401`, and nothing of it is
stored. A source with a verifier other than `none` and without a secret refuses every webhook.

### The options of the hmac verifier

| Option | Default | Meaning |
|---|---|---|
| `header` | none, required | The header that has the signature, such as `X-Signature`. |
| `algorithm` | `sha256` | The hash of the HMAC: `sha1`, `sha256` or `sha512`. |
| `encoding` | `hex` | How the signature is written: `hex` or `base64`. |
| `prefix` | none | What the value of the header has before the signature, such as `sha256=`. |

### Dedupe modes

A sender that gets no answer in time sends a webhook again. A source stores a webhook that it
knows only once: the sender gets the id of the first event again, with the header
`Postfly-Duplicate: true`, and nothing is delivered a second time.

| Mode | A webhook is known by |
|---|---|
| `provider_id` | The id that the provider gives it: the header `X-GitHub-Delivery` for `github`, the `id` in the body for `stripe`. The verifiers `hmac` and `none` know no such id, so nothing is recognized. |
| `body_hash` | Its body. Two webhooks with the same bytes are one. |
| `header` | The value of the header that `dedupeHeader` names, such as `X-Request-Id`. |
| `none` | Nothing. Every request is a new event. |

## Destinations

A destination is a URL that Postfly sends events to. [Deliveries](deliveries.md) says what a
request to a destination looks like.

| Request | What it does |
|---|---|
| `GET /api/destinations` | Lists the destinations, the oldest first. |
| `POST /api/destinations` | Creates a destination. |
| `GET /api/destinations/{id}` | Shows one destination. |
| `PATCH /api/destinations/{id}` | Changes a destination. |
| `DELETE /api/destinations/{id}` | Deletes a destination. One that a connection uses is refused with `409`. |
| `POST /api/destinations/{id}/pause` | Pauses a destination: nothing is sent to it, and its deliveries wait. |
| `POST /api/destinations/{id}/resume` | Ends the pause. What waited is sent. |
| `POST /api/destinations/{id}/test` | Sends [a test request](deliveries.md#a-test-request) and answers with what came of it. |

### The fields of a destination

| Field | Default | Meaning |
|---|---|---|
| `name` | none, required | What the destination is called. Up to 100 characters, on one line. |
| `url` | none, required | Where to send: a URL that starts with `http://` or `https://`, of up to 2,000 characters. |
| `headers` | none | Headers that every request to the destination gets, such as a token: an object with a text for each name. Up to 50. See [The headers of the destination](deliveries.md#2-the-headers-of-the-destination). |
| `signingSecret` | none | With one, Postfly signs every request, see [Checking that a request comes from Postfly](deliveries.md#checking-that-a-request-comes-from-postfly). Up to 1,000 characters. |
| `timeoutMs` | `10000` | How long an attempt may take, in milliseconds: `100` to `60000`. |
| `maxConcurrency` | `5` | How many deliveries may be under way to the destination at once: `1` to `1000`. |
| `paused` | `false` | The same as `/pause` and `/resume`. |

- **The headers are secrets as a whole.** An answer has their names (`headerNames`) and no
  value. Because nobody can read them back, a change sets or removes them one by one and
  leaves the others:

  ```json
  {"headers": {"X-Api-Key": "a new value", "X-Old-Token": null}}
  ```

  `"headers": null` takes them all away. `headerNames` is `null` for headers that Postfly
  cannot read, because they were stored with another encryption key.
- **No answer shows the signing secret.** `signingSecretSet` and `signingSecretHint` are what
  `secretSet` and `secretHint` are for a source.
- **A destination that is saved is not checked for where it leads.** Whether Postfly may send
  to an address is decided when a request is sent, see
  [Where Postfly may send](configuration.md#where-postfly-may-send).

## Connections

A connection sends the events of one source to one destination. A source can have several, and
so can a destination.

| Request | What it does |
|---|---|
| `GET /api/connections` | Lists the connections, the oldest first. `?source=<id>` and `?destination=<id>` narrow the list. |
| `POST /api/connections` | Creates a connection. |
| `GET /api/connections/{id}` | Shows one connection. |
| `PATCH /api/connections/{id}` | Changes a connection. |
| `DELETE /api/connections/{id}` | Deletes a connection, with its deliveries. The events stay. |

### The fields of a connection

| Field | Default | Meaning |
|---|---|---|
| `sourceId` | none, required | The source. |
| `destinationId` | none, required | The destination. |
| `name` | none | What the connection is called. Up to 100 characters, on one line. |
| `filterRules` | `[]` | Which events go to the destination, see [Filters](filters.md). Without rules, all of them. |
| `retryPolicy` | see [Retries](retries.md#the-retry-policy) | How often and when a delivery is tried again. |
| `enabled` | `true` | A connection that is not enabled gets no events. |

- **A connection keeps its source and its destination.** A change cannot name another one.
  Create another connection instead.
- **The filter rules and `enabled` count when an event arrives.** A change does nothing to the
  deliveries of the events that came before it.
- **The retry policy counts when an attempt has failed.** A change applies to every delivery
  of the connection that is still under way.

## Events

An event is a webhook that a source stored. Nothing creates or changes one through the API.
Postfly deletes an event with its deliveries once it is older than
[the setting](configuration.md#old-events) says, 90 days unless it is changed.

| Request | What it does |
|---|---|
| `GET /api/events` | Lists the events, the newest first, a page at a time. |
| `GET /api/events/{id}` | Shows one event, with its headers, its deliveries and their attempts. |
| `GET /api/events/{id}/body` | Answers with the body of the event, byte for byte. |
| `POST /api/events/{id}/replay` | Sends the event again, see [Sending again](deliveries.md#sending-again). |

### The list

| Parameter | The events that |
|---|---|
| `source` | belong to the source with this id |
| `state` | have a delivery in this state: `PENDING`, `IN_FLIGHT`, `RETRYING`, `SUCCEEDED`, `FAILED` or `FILTERED` |
| `from` | were received at this time or later |
| `to` | were received before this time |
| `q` | have this id or this dedupe key, or a header with exactly this value. Up to 500 characters. |

Several parameters narrow the list together. A value that fits nothing gives an empty list.

A page has up to `limit` events: 50 by itself, 200 at most.

```json
{
  "items": [],
  "nextCursor": "MjAyNi0wMS0zMVQxMjowMDowMFosMDE5YjFmNmQtMDJhYS03ZTYxLThjMGYtMWEyYjNjNGQ1ZTZm"
}
```

- **`nextCursor` is the way to the next page.** Send it as `cursor`, with the other
  parameters as they were. It is `null` on the last page.
- **A cursor is a place in the list**, not a number of events to skip. Events that arrive
  while you page neither show up twice nor hide another one.
- **An event in the list has no headers and no body.** `deliveryCounts` says how many
  deliveries it has in each state.

### One event

- **`verified`** says whether the verifier of the source accepted the signature. It is
  `false` for a source with the verifier `none`.
- **`headers`** are the headers that the webhook came with, in their order. One that carries a
  token, a cookie or a signature is there by its name, with `"value": null` and
  `"redacted": true`, see [Headers that are not shown](configuration.md#headers-that-are-not-shown).
- **`deliveries`** has a delivery for each connection that the event went to, the oldest
  first, each with its `attempts`. [Deliveries](deliveries.md) says what the states mean.
- **The body has a URL of its own.** It is answered as a file to save
  (`application/octet-stream`), whatever its sender said it is: a body is whatever anyone sent
  to a source, and a browser must not show it as a page of Postfly.

## Deliveries and stats

| Request | What it does |
|---|---|
| `POST /api/deliveries/{id}/retry` | Sends a failed delivery again, see [Sending again](deliveries.md#sending-again). |
| `POST /api/deliveries/bulk-retry` | Does that for the failed deliveries to one destination, see [Retrying everything that failed at a destination](deliveries.md#retrying-everything-that-failed-at-a-destination). |
| `GET /api/stats` | Says how many deliveries wait and how many failed, see [What waits and what failed](deliveries.md#what-waits-and-what-failed). |
| `GET /api/stats/activity` | Counts the webhooks and the attempts of a period, see [What came in and how it went](deliveries.md#what-came-in-and-how-it-went). |

### The activity

| Parameter | What it says |
|---|---|
| `period` | `24h`, `7d` or `30d`: the last 24 hours by the hour, the last 7 days by 6 hours, or the last 30 days by the day. `24h` by itself. |
| `timeZone` | The time zone whose hours and days the parts of the period begin at, such as `Europe/Berlin`. `UTC` by itself. |

## The instance

| Request | What it does |
|---|---|
| `GET /api/instance` | Says which Postfly this is. |

```json
{
  "version": "0.1.0",
  "publicUrl": "https://postfly.example.com",
  "retentionDays": 90
}
```

- `version` is the version of Postfly that answers.
- `publicUrl` is the address at which Postfly is reached from outside, without a slash at its
  end. It is what `POSTFLY_PUBLIC_URL` says, see
  [The public URL](configuration.md#the-public-url). The webhooks of a source go to this
  address, `/in/` and the slug of the source.
- `retentionDays` is how many days Postfly keeps an event. After that it deletes the event with
  its deliveries. It is what `POSTFLY_RETENTION_DAYS` says, see
  [Old events](configuration.md#old-events).

## The OpenAPI document

| Request | What it does |
|---|---|
| `GET /api/openapi.json` | Answers with the OpenAPI document of the API, as JSON. |
| `GET /api/openapi.json.yaml` | The same, as YAML. |

Like the rest of the API, the document takes a sign-in or an API key.

- It is OpenAPI 3.1, and it has every request of this guide: its fields, its parameters, its
  answers and who it lets in.
- It has no texts that explain. Those are here.
- Every request has a name of its own (`operationId`), such as `listSources`. A client that is
  generated from the document calls the requests by these names.
