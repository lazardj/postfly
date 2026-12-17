# Load test

This test sends webhooks to Postfly and measures two things: how many webhooks Postfly takes in
a second, and how long it takes to answer one. It also shows how fast Postfly delivers what it
received.

It runs Postfly as [../compose.yml](../compose.yml) starts it, built from this checkout, in a
Compose project of its own with a new, empty database. It does not touch the data of a Postfly
that you started from that file, and it removes everything when it ends.

## Running it

You need Docker with Compose 2.24 or newer.

```sh
deploy/loadtest/run.sh
```

The script builds Postfly, starts it, and then:

1. Creates a source, and a connection from it to a destination that answers every request with
   `204` and keeps nothing ([seed.sql](seed.sql)).
2. Warms Postfly up for 15 seconds. A Java program is slow in its first seconds. What is sent
   in this time is removed again and not counted.
3. Sends webhooks for one minute with [k6](https://grafana.com/docs/k6/latest/)
   ([ingest.js](ingest.js)): 50 senders, each posting one webhook after another as fast as
   Postfly answers. A webhook is 1 KB of JSON.
4. Waits until Postfly has delivered everything.
5. Prints the summary of k6, and what the database knows about the deliveries
   ([report.sql](report.sql)).

Settings are environment variables:

| Variable | Default | Meaning |
|---|---|---|
| `SENDERS` | `50` | How many send at the same time. |
| `DURATION` | `60s` | For how long they send. |
| `RATE` | `0` | Webhooks in a second. With `0`, the senders send as fast as they can. |
| `DELIVER` | `true` | With `false` there is no connection: Postfly receives and delivers nothing. |
| `AT_ONCE` | `5` | How many requests may be under way to the destination at the same time. |
| `WARMUP` | `15s` | How long the warm-up lasts. |
| `DRAIN_SECONDS` | `300` | The longest wait for the deliveries after the last webhook. |
| `KEEP` | `false` | With `true`, everything keeps running afterwards, so that you can look at it. |

For example, 1,000 webhooks a second for five minutes:

```sh
RATE=1000 DURATION=5m deploy/loadtest/run.sh
```

After a run with `KEEP=true`, remove everything with:

```sh
docker compose -f deploy/loadtest/compose.yml down --volumes
```

## Reading the result

From k6:

- `http_reqs` is the number of webhooks, and how many that is in a second.
- `http_req_duration` is the time from sending a webhook to Postfly's answer. Postfly answers
  when the event is stored. `med` is the median, `p(99)` the time that 99 of 100 webhooks
  stayed under.
- `checks` must be at 100%: Postfly answered every webhook with `200`. The script fails
  otherwise.
- `dropped_iterations` appears only with `RATE`. It counts the webhooks that k6 could not send
  in time, because all senders were waiting for answers. A few at the start mean nothing. Many
  mean that Postfly does not keep up with the rate.

From the database:

- `Delivered in a second` counts from the arrival of the first webhook to the end of the last
  delivery.
- `From received to delivered` is the time an event took from its arrival until the
  destination had answered. In a run at full speed this is mostly the time in the queue,
  because the webhooks come faster than one destination takes them. Use `RATE` to see the
  delay under a load that Postfly keeps up with.

## Baseline

Measured on 13 December 2026 on a MacBook Pro with an Apple M3 Pro (11 cores) and 18 GB of
memory, with Docker Desktop 27.3 set to 11 CPUs and 8 GB. k6, Postfly, PostgreSQL 18 and the
destination all ran in Docker on this one machine and shared its processor.

| Run | Received in a second | Median answer | 95% under | 99% under | Delivered in a second |
|---|---|---|---|---|---|
| `DELIVER=false` | 7,963 | 5.3 ms | 12.4 ms | 19.9 ms | none |
| Defaults | 5,935 | 7.1 ms | 16.6 ms | 27.2 ms | 2,073 |
| `AT_ONCE=50` | 4,646 | 9.2 ms | 22.5 ms | 38.2 ms | 3,238 |
| `RATE=1000` | 1,000 | 0.8 ms | 1.5 ms | 3.7 ms | 993 |

Every webhook was accepted in every run, and every event was delivered.

- **Receiving.** Postfly takes about 8,000 webhooks a second when it delivers nothing, and
  about 6,000 while it delivers at the same time.
- **Delivering.** To one destination that answers at once, Postfly delivers about 2,000 events
  a second with the destination's limit of 5 requests at a time, and about 3,200 with a limit
  of 50. A real destination takes longer to answer, and then its limit decides: 5 requests at
  a time to a destination that answers in 100 ms are 50 deliveries a second.
- **At 1,000 webhooks a second**, Postfly kept up. Half of the events were delivered within
  0.25 seconds of their arrival, and 99 of 100 within 0.5 seconds. That half second is the
  interval at which the worker looks at the queue (`POSTFLY_WORKER_POLL_INTERVAL_MS`).

## What the test has found

Two things were slow when this test first ran. Both are fixed, and the numbers above are from
after the fixes.

- **PostgreSQL's JIT compiler.** With some 100,000 deliveries waiting, PostgreSQL compiled the
  statement that takes deliveries off the queue at every call, which took far longer than
  running it. In the run with the defaults, Postfly delivered 40 events a second, and 290,000
  were still waiting five minutes after the last webhook. Postfly now turns the JIT compiler
  off for its connections.
- **How often autovacuum looks.** The deliveries wait in a table that changes all the time.
  Between two runs of PostgreSQL's autovacuum, which by default looks once a minute, taking
  deliveries off the queue got slower and slower. At 1,000 webhooks a second, 1 of 100 events
  took about 9 seconds or longer to be delivered, against half a second now. The database of
  the Compose file looks every 10
  seconds, and [the configuration guide](../../docs/configuration.md#the-database) says the
  same for a PostgreSQL server of your own.

## What it does not measure

- **Checking signatures.** The source of the test has no signing secret. A secret is stored
  encrypted, so it cannot be written into the database by a script, and Postfly has no API yet
  to create a source through.
- **A network.** Everything runs on one machine, and the destination answers at once.
- **Many sources and destinations.** There is one of each.
- **Retries.** Every delivery succeeds at its first attempt.
