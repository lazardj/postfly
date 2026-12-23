---
title: Deliveries
description: What a destination gets from Postfly, how it checks that a request comes from Postfly,
  and what Postfly makes of the answer.
---

# Deliveries

When an event matches a connection, Postfly sends it to the destination of that connection.
This page says when a delivery is sent, what the destination gets, how it can check that a
request comes from Postfly, and what Postfly makes of the answer. What happens after an
attempt that failed is in [Retries](retries.md).

## When a delivery is sent

A delivery waits in a queue in the database until it is due. A new delivery is due at once.
One that failed is due when the wait of its retry policy is over. Every instance of Postfly
has a worker that takes the deliveries that are due off the queue and sends them, many at the
same time.

- **The longest due first.** This is not the order in which the events came. Deliveries are
  under way at the same time, and one that fails is tried again later, so a destination can
  get a newer event before an older one.
- **Not more at once than the destination may have.** A destination has a limit on the
  requests that are under way to it at the same time, which is 5 unless you change it. What
  is over the limit waits in the queue. It does not hold up the deliveries to other
  destinations. Each instance of Postfly counts for itself: with two instances, a destination
  can get twice as many requests at once.
- **Nothing to a paused destination.** Its deliveries wait until it is resumed.
- **At least once.** A destination can get the same delivery more than once: when its answer
  does not come in time, or when [an attempt is cut off](#when-an-attempt-is-cut-off) before
  the answer is stored. The header `Idempotency-Key` is there for that, see
  [Handling a delivery once](#handling-a-delivery-once).

How many deliveries an instance sends at once, and how often it looks at the queue, is in
[Configuration](configuration.md#the-delivery-worker).

## The request

Postfly sends the event as it received it:

- **The same method.** A webhook arrives as `POST`, `PUT` or `PATCH`.
- **The same body**, byte for byte. Postfly never parses a body and writes it out again.
- **To the URL of the destination**, exactly as it was entered. Nothing of the path or the
  query string that the source used is added to it.

Every attempt uses a connection of its own, over HTTP/1.1.

```http
POST /hooks/billing HTTP/1.1
Content-Type: application/json
User-Agent: GitHub-Hookshot/abc1234
X-GitHub-Event: push
Authorization: Bearer the-token-of-the-destination
Postfly-Event-Id: 019b1f6e-5a10-7c3e-9d42-6f0a8b1c2d3e
Postfly-Delivery-Id: 019b1f6e-5a2c-7b08-a1f5-3c9d7e6f5a4b
Postfly-Attempt: 1
Idempotency-Key: 019b1f6e-5a10-7c3e-9d42-6f0a8b1c2d3e:019b1f6d-02aa-7e61-8c0f-1a2b3c4d5e6f
Postfly-Signature: t=1700000000,v1=c66208fca7fcb1ff7c605499eaadd0f661865918ab0e7c40af8f9cc3b659e5d5
Connection: close
Host: billing.example.com
Content-Length: 16

{"type": "test"}
```

## The headers

The headers come from three places. Where two of them have a header of the same name, the
later one counts.

### 1. The headers of the event

Postfly passes on the headers that the source sent, in the same order and spelling, with these
exceptions:

| Not passed on | Why |
|---|---|
| `Connection`, `Keep-Alive`, `Proxy-Authenticate`, `Proxy-Authorization`, `Proxy-Connection`, `TE`, `Trailer`, `Transfer-Encoding`, `Upgrade` | They describe the connection from the source to Postfly. The same goes for every header that the source named in `Connection`. |
| `Host`, `Content-Length`, `Expect` | Postfly sets them for the request that it makes. |
| `Accept-Encoding` | Postfly reads the answer itself, and it reads it as it comes. |
| `Cookie` | Cookies are between the source and Postfly. |
| `Postfly-Event-Id`, `Postfly-Delivery-Id`, `Postfly-Attempt`, `Idempotency-Key`, `Postfly-Signature`, `Postfly-Test` | Postfly sets them itself, so that a destination can rely on them. |

`User-Agent` is passed on like any other header. For an event that came without one, Postfly
sends `User-Agent: Postfly`.

### 2. The headers of the destination

A destination can have headers of its own, for example a token that the receiving service asks
for. They are stored encrypted, and they are sent with every request to that destination.

A destination cannot set a header of the table above, except `Cookie`. A value must not
contain a line break or another control character. A value with characters that are not ASCII
is sent as UTF-8.

### 3. The headers of Postfly

| Header | Value |
|---|---|
| `Postfly-Event-Id` | The id of the event. It is the same at every destination that gets the event. |
| `Postfly-Delivery-Id` | The id of the delivery: this event, to this destination. It is the same for every attempt. |
| `Postfly-Attempt` | Which attempt this is: `1` for the first one. |
| `Idempotency-Key` | The id of the event, a colon, and the id of the connection. It is the same for every attempt. |
| `Postfly-Signature` | The signature of the request. Only for a destination that has a signing secret. |
| `Postfly-Test` | `true`. Only on [a test request](#a-test-request), which carries no event. |

Postfly tries a delivery again when it gets no answer in time, and the destination may have
done its work by then: see [Handling a delivery once](#handling-a-delivery-once).

## Handling a delivery once

Postfly delivers at least once. A destination can get a delivery again: when its answer did not
come in time, when [an attempt was cut off](#when-an-attempt-is-cut-off), and after a backup of
the database was restored. Much of what a destination does with an event can happen twice
without harm. For the rest, there is `Idempotency-Key`:

- **It names the event and the connection:** the id of the event, a colon, and the id of the
  connection. Every attempt of a delivery has the same key, and so has a retry or a replay of it
  ([What the destination gets](#what-the-destination-gets)).
- **An event has a key for each connection.** An event that goes to two destinations, or through
  two connections to one destination, has a key for each.

A destination that must not do the same work twice keeps the keys of what it handled, in the
transaction that does the work. With PostgreSQL, a table:

```sql
CREATE TABLE handled_webhooks (
  idempotency_key text PRIMARY KEY,
  handled_at timestamptz NOT NULL DEFAULT now()
);
```

The transaction that handles a delivery starts with the key:

```sql
INSERT INTO handled_webhooks (idempotency_key) VALUES ($1) ON CONFLICT DO NOTHING;
```

- **The insert added a row:** the delivery is new. Do the work, commit, and answer `200`.
- **The insert added no row:** the delivery was handled before. Answer `200` and do nothing
  else.
- **The work failed:** the transaction is rolled back, the key with it, and the next attempt
  does the work.

The same delivery at the same moment waits at the insert until the first one has committed or
rolled back, and then finds the key or adds it. Keep a key at least as long as Postfly keeps the
event ([Old events](configuration.md#old-events)): its event can be replayed as long as it is
there.

Deliveries do not come in the order in which their events came
([When a delivery is sent](#when-a-delivery-is-sent)). A destination that needs an order goes by
what the event says, such as a time or a version that the provider put in it.

## Checking that a request comes from Postfly

Give the destination a signing secret, and Postfly signs every request to it:

```text
Postfly-Signature: t=1700000000,v1=c66208fca7fcb1ff7c605499eaadd0f661865918ab0e7c40af8f9cc3b659e5d5
```

- `t` is the time of the attempt, in seconds since 1970.
- `v1` is an HMAC-SHA256 in lower-case hex. Its key is the signing secret. What is signed is
  the value of `t` as it stands in the header, a dot, and the bytes of the body.

The line above is the signature of the body `{"type": "test"}` with the secret `s3cret`. This
gives the same value:

```sh
printf '1700000000.{"type": "test"}' | openssl dgst -sha256 -hmac 's3cret'
```

To check a request:

1. Take `t` and `v1` from the header.
2. Compute the HMAC over `t`, a dot and the body **as it arrived**, before anything parses it.
3. Compare the result with `v1`, with a comparison that takes the same time whatever the
   values are.
4. Refuse a request whose `t` is more than a few minutes old. Somebody who has recorded a
   request can then not send it again later.

Every attempt is signed when it is sent, so a retry has a time of its own.

In Python:

```python
import hashlib
import hmac
import time


def is_from_postfly(secret: str, header: str, body: bytes, max_age_seconds: int = 300) -> bool:
    parts = dict(part.split("=", 1) for part in header.split(",") if "=" in part)
    t, v1 = parts.get("t", ""), parts.get("v1", "")
    if not t.isdigit():
        return False
    signed = t.encode() + b"." + body
    expected = hmac.new(secret.encode(), signed, hashlib.sha256).hexdigest()
    in_time = abs(time.time() - int(t)) <= max_age_seconds
    return hmac.compare_digest(expected.encode(), v1.encode()) and in_time
```

## The answer

The status of the answer decides what happens to the delivery: a `2xx` status means that it is
delivered. [Retries](retries.md) has the other cases.

- **Postfly does not follow redirects.** A `3xx` status is an answer like any other, and the
  delivery fails with it. Enter the URL that the redirect points to.
- **The answer counts as soon as its status and headers are there.** Postfly keeps the status,
  the headers and the first 2 KB of the body, so that you can see them with the delivery. It
  does not read the rest of a longer body.
- The body is read as UTF-8, unless the `Content-Type` of the answer names another charset.
- An answer with more than 200 headers, or with a header line of more than 16 KB, is not
  accepted. The attempt counts as failed.

## The timeout

A destination has a timeout, which is 10 seconds unless you change it. It is the time for the
whole attempt: looking up the host name, connecting, sending the request, and waiting until
the status and the headers of the answer are there.

When the time is up before that, the attempt has failed, and the delivery is tried again later.
The destination may still have received the request. So a destination should answer quickly,
and do work that takes long after it has answered.

## When an attempt is cut off

An attempt is cut off when Postfly cannot store what it came to: Postfly is stopped or crashes
while the request is under way, or it loses its database. Postfly cannot know then whether the
destination got the request, so it makes the attempt again.

- **A worker holds a delivery for a limited time.** That is the timeout of the destination
  plus 30 seconds: 40 seconds from the start of the attempt, with a timeout of 10 seconds.
- **A delivery that is held for longer goes back in the queue.** Every worker looks for such
  deliveries when it starts and every 30 seconds after that, whichever instance of Postfly
  held them. The delivery is due at once then.

So with a timeout of 10 seconds, an attempt that was cut off is made again 40 to 70 seconds
after it began. If no instance of Postfly is running then, it is made again when one starts.

Until the next attempt has ended, the delivery shows this as what went wrong:

> The attempt was cut off: Postfly stopped or failed before it could store a result. The
> destination may have received the request.

The attempt that was cut off keeps its number, so the next request has the next number in
`Postfly-Attempt`. Its `Idempotency-Key` is the same.

## HTTPS

For a URL that starts with `https://`, Postfly checks the certificate of the destination. The
certificate must be valid, it must be for the host name in the URL, and it must come from a
certificate authority that Java trusts. No setting turns this check off.

For a destination with a certificate from an authority of your own, start Postfly with a trust
store that has this authority in it. These are Java's own settings, and Postfly's container
takes them from the environment variable `JAVA_TOOL_OPTIONS`:

```sh
JAVA_TOOL_OPTIONS=-Djavax.net.ssl.trustStore=/certs/ca.p12 -Djavax.net.ssl.trustStorePassword=secret
```

The trust store takes the place of Java's list of authorities. If Postfly also sends to
destinations on the public internet, their authorities must be in it too.

## Where Postfly sends

Before every attempt, Postfly looks up the addresses of the destination's host and checks them
against the rules in [Where Postfly may send](configuration.md#where-postfly-may-send). The
request then goes to an address that was checked.

## When an attempt cannot be made

The delivery shows why an attempt failed. Some failures have nothing to do with the
destination's answer:

| What is wrong | What happens to the delivery |
|---|---|
| Postfly may not send to the address of the destination. | It fails. |
| The URL of the destination is not a URL that starts with `http://` or `https://`, or it has a user name or a password in it. | It fails. |
| A header of the destination cannot be sent. | It fails. |
| The host name of the destination has no address right now. | It is tried again. |
| The headers or the signing secret of the destination cannot be decrypted, because they were stored with another [encryption key](configuration.md#encryption-key) than the one that Postfly has. | It is tried again. |

## What waits and what failed

`GET /api/stats` says in numbers how the deliveries are doing right now. The dashboard of the
web UI shows them, and a program can watch them with an API key.

```json
{
  "queue": {"pending": 12, "inFlight": 3, "retrying": 2},
  "failed": {
    "total": 7,
    "byDestination": [
      {
        "destinationId": "019b1f6c-9d3e-7a10-b2c4-5d6e7f8091a2",
        "count": 7,
        "firstFailedAt": "2026-03-01T09:14:07.120Z",
        "lastFailedAt": "2026-03-01T11:52:40.003Z"
      }
    ]
  }
}
```

- **`queue` counts the deliveries that are not at an end yet.** A `pending` one waits for its
  first attempt, an `inFlight` one is being sent, and a `retrying` one waits for another
  attempt after one that failed.
- **`failed` counts the deliveries that failed and were not sent again.** A failed delivery
  counts until a retry or a replay repeats it, or until its event is deleted as an
  [old one](configuration.md#old-events). If the repeat fails too, it is the one that counts.
  So `count` is how many deliveries a
  [bulk retry](#retrying-everything-that-failed-at-a-destination) of the destination retries.
- **`byDestination` has the destinations where something failed,** the one with the most
  first. `firstFailedAt` and `lastFailedAt` say when the first and the last of these
  deliveries failed.
- **The numbers are counted when you ask.** Postfly keeps no totals, so there is no number of
  all deliveries that ever succeeded. What became of one event shows at the event. The
  [metrics](configuration.md#metrics) count, for each instance, what it did since it started.

## What came in and how it went

`GET /api/stats/activity` counts the webhooks that arrived and the attempts that were made in a
period, part by part: the last 24 hours by the hour, the last 7 days by 6 hours, or the last 30
days by the day. The dashboard of the web UI draws them, in the time zone of your browser, for
the period that you choose there. Its address keeps the choice (`/dashboard?period=7d`).
[The API](api.md#the-activity) has the parameters. This is the answer for the last 24 hours,
with one of its 24 parts:

```json
{
  "period": "24h",
  "timeZone": "Europe/Berlin",
  "parts": [
    {
      "start": "2026-03-01T11:00:00Z",
      "end": "2026-03-01T12:00:00Z",
      "events": [
        {"sourceId": "019b1f6c-7d2a-7c40-9e1b-3a4b5c6d7e8f", "count": 42},
        {"sourceId": "019b1f6c-8e1f-7b20-a3d5-6e7f8091a2b3", "count": 3}
      ],
      "attempts": {"succeeded": 51, "otherStatus": 4, "noAnswer": 1}
    }
  ]
}
```

- **`parts` covers the period, the earliest part first.** The last part has the moment of the
  request in it, and ends after it. A part begins at a whole hour of the clock of `timeZone`:
  every hour, at 0, 6, 12 and 18 o'clock, or at midnight. When that clock is put forward or
  back, a part with the hour that it skips or has twice is an hour shorter or longer.
- **`events` counts the webhooks that each source stored in the part,** the source with the
  most first. A source that stored none is left out, and so is a duplicate, which Postfly does
  not store.
- **`attempts` counts the attempts to send a delivery that were made in the part.** The
  destination answered `succeeded` ones with a 2xx status and `otherStatus` ones with another
  status. `noAnswer` ones got none, because of a timeout, a refused connection or an address
  that [Postfly does not send to](#where-postfly-sends). A delivery that is retried has an
  attempt for each time that it is sent. The success rate of the dashboard is the share of
  the attempts that succeeded, not of the deliveries.
- **The numbers are counted when you ask.** A request reads the webhooks and the attempts of
  the period, so the longer the period and the more arrived in it, the longer it takes. Postfly
  deletes [old events](configuration.md#old-events) with their attempts, so a period that goes
  back further than that has nothing in its first parts.

## Sending again

A delivery that has ended is final: Postfly never sends it again by itself. You can ask for
it, in the web UI or through the API, in two ways. Both store a new delivery and leave the
old one as it is, with its attempts, so that an event keeps the whole story of what happened
to it. Every new delivery names the delivery that it repeats.

| | Replay an event | Retry a failed delivery |
|---|---|---|
| What is sent again | The event, through every enabled connection of its source, or through the connections that you name. | One delivery that failed: the same event through the same connection. |
| Filter rules and `enabled` | Count as they are now, as if the event had just arrived. A delivery that the rules keep out is stored as filtered. | Do not count. The delivery was routed when the event arrived. |
| How often | As often as you ask. Two replays send the event twice. | Once. If the retry fails too, the retry is the one to retry. |
| The request | `POST /api/events/{id}/replay` | `POST /api/deliveries/{id}/retry` |

A replay goes through every enabled connection of the source when the request has no body.
To replay through some of them, name them:

```json
{"connectionIds": ["019b1f6d-02aa-7e61-8c0f-1a2b3c4d5e6f"]}
```

The source can have connections that it did not have when the event arrived. A replay goes
through those too.

### Retrying everything that failed at a destination

`POST /api/deliveries/bulk-retry` retries the failed deliveries to one destination: all of
them, or those that failed in a time range. [`GET /api/stats`](#what-waits-and-what-failed)
says how many there are at each destination.

```json
{
  "destinationId": "019b1f6c-9d3e-7a10-b2c4-5d6e7f8091a2",
  "from": "2026-03-01T00:00:00Z",
  "to": "2026-03-02T00:00:00Z"
}
```

- **`from` and `to` can be left out.** They go by when a delivery failed: at `from` or later,
  and before `to`.
- **Nothing is retried twice.** A failed delivery that was sent again already, by a retry or
  by a replay of its event, is left out. So it is safe to ask again when an answer got lost.
- **The answer says how many deliveries were retried.** They are in the queue then. What the
  destination makes of them shows at their events.

The web UI has a page for this, **Failed deliveries**. It lists the destinations where
deliveries failed, with how many and when, and retries them at a destination: all of them, or
those that failed in the last 15 minutes, hour, 24 hours or 7 days.

### What the destination gets

A new delivery is sent like any other, when the worker takes it off the queue. Its request has
the same body and the same headers of the event, and:

- **A new `Postfly-Delivery-Id`.**
- **`Postfly-Attempt` counts from `1` again.** The delivery has every attempt of the retry
  policy to go.
- **The same `Postfly-Event-Id` and the same `Idempotency-Key`**, because it is the same
  event through the same connection.

A destination that remembers the `Idempotency-Key` of what it has handled answers an event
that it knows with `200` and does not handle it again. That is what you want from a retry. A
destination that must handle a replayed event once more can tell the replay by its new
`Postfly-Delivery-Id`.

## A test request

Postfly can send a test request to a destination, to show whether the destination can be
reached and what it answers. A test request carries no event:

```http
POST /hooks/billing HTTP/1.1
Content-Type: application/json
Authorization: Bearer the-token-of-the-destination
Postfly-Test: true
Connection: close
Host: billing.example.com
Content-Length: 85
User-Agent: Postfly

{"type":"postfly.test","message":"A test request from Postfly. It carries no event."}
```

- **It is sent like a delivery.** It has the headers of the destination, it is signed if the
  destination has a signing secret, it goes by the destination's timeout, and Postfly checks
  the address first. So a test shows whether the destination takes the token and the
  signature.
- **It says that it is a test.** It has the header `Postfly-Test: true`, which no source and
  no destination can set, and none of the headers that name an event or a delivery.
- **Nothing of it is kept.** It is not a delivery: it is not tried again, and it does not
  count for the limit on the requests that are under way to the destination.
- **A paused destination gets it too.** That is how to try a destination before it is
  resumed.

Send one from the page of the destination in the web UI, or through the API with
`POST /api/destinations/{id}/test` (see [Destinations](api.md#destinations)). The answer says
whether the destination took the request as a delivery counts it, the status of its answer,
how long it took, and the start of the body of its answer.
