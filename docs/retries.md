---
title: Retries
description: When Postfly tries a delivery that failed again, how long it waits in between, and how
  a destination asks for more time.
---

# Retries

When an attempt to deliver an event fails, Postfly tries again later. How often it tries and
how long it waits in between is set by the retry policy of the connection.

## What is tried again

| The attempt ends with | What happens to the delivery |
|---|---|
| A `2xx` status | It is delivered. |
| `408`, `429` or a `5xx` status | It is tried again. |
| A timeout, or a connection that fails | It is tried again. |
| Another `4xx` status | It fails. With `retryOn4xx` in the policy, it is tried again. |
| A redirect (`3xx`) or any other status | It fails. Postfly does not follow redirects. |
| An attempt that Postfly cannot make: it may not send to the destination, or cannot use its URL or its headers | It fails. |
| An attempt that is [cut off](deliveries.md#when-an-attempt-is-cut-off): Postfly stopped or failed before it stored a result | It is tried again, at once when Postfly finds it. |

A delivery is tried a limited number of times. When the last allowed attempt fails, the
delivery fails, whatever the reason was. An attempt that was cut off counts as one of them. A
delivery does not fail by it, though: when the last allowed attempt is cut off, Postfly makes
one more.

A failed delivery is final. Postfly does not try it again by itself. You can
[retry it by hand](deliveries.md#sending-again), which stores a new delivery with every
attempt of the policy to go.

[Deliveries](deliveries.md) says what an attempt is: what Postfly sends, how long it waits, and
when an answer counts.

## The retry policy

A retry policy is a JSON object. This is the policy of a connection that does not set its own:

```json
{
  "maxAttempts": 8,
  "schedule": ["10s", "30s", "2m", "10m", "1h", "6h", "12h"],
  "jitter": 0.2,
  "retryOn4xx": false
}
```

| Field | Meaning | Allowed values |
|---|---|---|
| `maxAttempts` | How often a delivery is tried at most, the first try included. | A whole number from 1 to 100. |
| `schedule` | The wait before the second try, before the third, and so on. | A list of 1 to 100 waits. Each wait is from 1 second to 30 days. |
| `jitter` | How far a wait may be off, as a part of the wait. | A number from 0 to 1. |
| `retryOn4xx` | Whether an answer with a `4xx` status is tried again. | `true` or `false`. |

A field that is left out keeps the value shown above. A policy has no other fields.

A wait is a whole number and a unit, in quotes: `s` for seconds, `m` for minutes, `h` for
hours, `d` for days. `"90s"` and `"2h"` are waits. `"1.5h"` and `"1h30m"` are not.

### The schedule

With the policy above, a delivery that keeps failing goes like this:

| Attempt | When |
|---|---|
| 1 | At once, when the event arrives. |
| 2 | 10 seconds after attempt 1 failed. |
| 3 | 30 seconds after attempt 2 failed. |
| 4 | 2 minutes after attempt 3 failed. |
| 5 | 10 minutes after attempt 4 failed. |
| 6 | 1 hour after attempt 5 failed. |
| 7 | 6 hours after attempt 6 failed. |
| 8 | 12 hours after attempt 7 failed. If this one fails too, the delivery fails. |

That is a little over 19 hours from the first attempt to the last.

When a policy allows more tries than its schedule has waits, the last wait is used again. This
policy tries up to five times and waits one minute before every retry:

```json
{"maxAttempts": 5, "schedule": ["1m"]}
```

A policy with `"maxAttempts": 1` never tries again:

```json
{"maxAttempts": 1}
```

### Jitter

Jitter moves every wait by a random amount, so that the retries of many deliveries do not all
reach the destination at the same moment. The number is the part of the wait that it may be
off, in either direction. With `0.2`, a wait of 10 seconds becomes anything from 8 to 12
seconds, and a wait of 1 hour anything from 48 to 72 minutes.

`0` turns jitter off:

```json
{"schedule": ["5s", "1m", "15m"], "jitter": 0}
```

### Retrying 4xx answers

A `4xx` status usually means that the destination does not want the request, and that sending
it again will not change the answer. So a delivery fails on a `4xx`, except for `408` and
`429`, which ask for another try.

Some destinations answer with a `4xx` for something that passes, for example `404` while they
are being deployed. For those, turn on `retryOn4xx`:

```json
{"retryOn4xx": true}
```

## When the destination asks for more time

A destination can send a `Retry-After` header with an answer that is tried again. The value is
a number of seconds or an HTTP date:

```text
Retry-After: 120
Retry-After: Fri, 06 Mar 2026 12:00:25 GMT
```

- **It can make the wait longer**, up to four times the wait of the schedule. After the first
  attempt of the policy above, the scheduled wait is 10 seconds. `Retry-After: 30` makes it 30
  seconds. `Retry-After: 3600` makes it 40 seconds.
- **It cannot make the wait shorter.** `Retry-After: 1` leaves the 10 seconds as they are.
- **It does not change what is tried again.** A `404` with `Retry-After` still fails, unless
  the policy has `retryOn4xx`.

## When a policy is wrong

A policy is checked when a connection is saved. A policy that cannot be used is refused, and
the message names the problem:

```text
"maxAttempts" must be a whole number from 1 to 100.
```
