---
title: Providers
description: How to send the webhooks of GitHub, Stripe and other senders that sign with an HMAC
  to a source of Postfly.
---

# Providers

A source checks that each webhook comes from the sender that it expects, by the signature that
the sender puts in a header. Its verifier says how. This guide says, for each kind of sender, how
to set up the source and what to enter at the sender.

| Sender | Verifier | The signature is in | A webhook sent twice is known by |
|---|---|---|---|
| [GitHub](#github) | **GitHub** | `X-Hub-Signature-256` | The header `X-GitHub-Delivery` |
| [Stripe](#stripe) | **Stripe** | `Stripe-Signature` | The `id` of the event, in the body |
| [A sender that signs the body with an HMAC](#another-sender-that-signs-with-an-hmac) | **HMAC** | A header that you name | Its body, or a header that you name |
| [A sender that does not sign](#a-sender-that-does-not-sign) | **None** | Nowhere | Its body, or a header that you name |

A webhook without a signature, or with a wrong one, is refused with `401`, and nothing of it is
stored. So is every webhook of a source that checks a signature and has no secret.

A provider on the internet needs an address of Postfly that the internet reaches: a server with
a domain name, a reverse proxy with HTTPS, and
[`POSTFLY_PUBLIC_URL`](configuration.md#the-public-url) set to that address, so that the page of
a source shows the URL that the provider is given. [HTTPS with Caddy](security.md#https-with-caddy)
sets all of this up.

Postfly answers a webhook as soon as it has stored it, and delivers it afterwards. A provider
that waits only a few seconds for an answer never waits for your app.

## GitHub

### The source in Postfly

1. Make a secret, such as with `openssl rand -hex 32`.
2. Create a source with the verifier **GitHub**, and enter the secret in **Secret**.
3. Leave **Recognize a webhook that is sent twice** at **By the provider's id**.

### The webhook at GitHub

In the repository on GitHub, open **Settings**, then **Webhooks**, and click **Add webhook**.

| Field | What to enter |
|---|---|
| **Payload URL** | The URL of the source, from its page in Postfly. |
| **Content type** | `application/json`. With `application/x-www-form-urlencoded`, GitHub sends the JSON in a form field named `payload`, where a [filter rule](filters.md) cannot look into it. |
| **Secret** | The secret of the source. Without one, GitHub signs nothing, and the source refuses every webhook. |
| **Which events would you like to trigger this webhook?** | The events that your app needs. |
| **Active** | Checked. |

Click **Add webhook**. GitHub then sends a `ping` event, which is among the events in Postfly
at once. The webhooks of an organization are set up the same way, in the settings of the
organization.

### What Postfly checks

- `X-Hub-Signature-256` is `sha256=` and the HMAC-SHA256 of the body, in hex, with the secret
  as the key. The older header `X-Hub-Signature`, with SHA-1, is not accepted.
- `X-GitHub-Delivery` is the id of the delivery. A webhook with an id that the source has seen
  before is stored once: GitHub gets the id of the first event again, and nothing is delivered
  twice.

### Good to know

- GitHub sends a webhook of up to 25 MB, and Postfly takes one of up to 1 MiB unless
  [`POSTFLY_INGEST_MAX_BODY_BYTES`](configuration.md#webhook-body-size) says otherwise. A larger
  one is refused with `413`. A push with many commits can be larger.
- GitHub does not send a webhook again by itself when it got no answer. The **Recent
  Deliveries** of the webhook at GitHub show what Postfly answered, and send one again.
- `X-GitHub-Event` is the name of the event. A connection sends only some events with a
  [filter rule](filters.md#examples) on it, such as one that leaves the `ping` out:
  `[{"header": "X-GitHub-Event", "op": "neq", "value": "ping"}]`.

## Stripe

### The source in Postfly

Stripe makes the secret, once its endpoint is there. So the source comes first, without one.

1. Create a source with the verifier **Stripe**, and leave **Secret** empty. Until it has a
   secret, the source refuses every webhook.
2. Leave **Recognize a webhook that is sent twice** at **By the provider's id**.
3. Copy the URL of the source from its page.

### The endpoint at Stripe

In the Stripe Dashboard, open **Workbench**, then its tab **Webhooks**, and click
**Create an event destination**. Choose the events to send, choose **Webhook endpoint** as the
type of the destination, and enter the URL of the source as its **Endpoint URL**. Stripe renames
these steps from time to time: its guide
[Receive Stripe events in your webhook endpoint](https://docs.stripe.com/webhooks) has the names
of today.

The page of the new destination at Stripe has its signing secret, which starts with `whsec_`.
Click **Reveal secret**, copy all of it, `whsec_` too, and enter it in **Secret** in the settings
of the source in Postfly. Click **Save changes**.

### What Postfly checks

- `Stripe-Signature` has a timestamp, `t`, and a signature, `v1`: the HMAC-SHA256 of the
  timestamp, a full stop and the body, in hex, with the signing secret as the key. When the
  header has several `v1` signatures, one that fits is enough. Everything else in the header is
  not read.
- The timestamp is at most 300 seconds away from the clock of Postfly, earlier or later, unless
  **Tolerance in seconds** of the source says another number. A webhook that someone caught on
  its way is refused once that time is over, and cannot be sent again later. Keep the clock of
  the server right.
- The `id` of the event is a field at the top of the JSON body, such as
  `"id": "evt_1NG8Du2eZvKYlo2CUI79vXWy"`. A webhook with an id that the source has seen before is
  stored once. Stripe signs every attempt
  anew, so a retry of Stripe's has another timestamp and signature, and the same id.

When it gets no answer with a `2xx` status, Stripe tries again, in live mode for up to three
days.

### On your computer, with the Stripe CLI

Stripe cannot reach `localhost`, but the [Stripe CLI](https://docs.stripe.com/stripe-cli) can
send the events of your Stripe account there. With the slug of the source at its end:

```sh
stripe listen --all-snapshot --forward-to http://localhost:8080/in/the-slug
```

The command starts with a line such as `Ready! Your webhook signing secret is whsec_...`. That
secret is the CLI's own: enter it in the source. Then, in another terminal, send an event:

```sh
stripe trigger payment_intent.succeeded
```

## Another sender that signs with an HMAC

Many senders sign their webhooks the same way: an HMAC of the body, with a secret that you and
the sender share, in a header. The verifier **HMAC** checks such a signature. The form of the
source asks how the sender writes it:

| Field | What it says |
|---|---|
| **Header** | The header that has the signature, such as `X-Signature`. |
| **Hash** | The hash of the HMAC: SHA-256, SHA-1 or SHA-512. |
| **Encoding** | How the signature is written: as hex or as Base64. |
| **Prefix** | What the header has before the signature, such as `sha256=`. Empty if there is nothing. |

A sender that sends `X-Signature: sha256=` and the HMAC-SHA256 of the body in hex, for example,
needs **Header** `X-Signature`, **Hash** SHA-256, **Encoding** Hex and **Prefix** `sha256=`. The
[API](api.md#the-options-of-the-hmac-verifier) has the same options.

The command under **Send a test request** on the page of the source is signed as these fields
say. A request from the sender that is refused while the command gets in has its signature
written in another way than the fields say.

The verifier cannot check a signature of more than the body, such as one that has a timestamp or
the URL in it, or a signature made with a private key. Such a sender needs a verifier of its
own: [Adding a verifier](adding-a-verifier.md) says how one is written.

An HMAC has no id of the sender's, so **By the provider's id** recognizes nothing. If the sender
puts an id of its own in a header, choose **By a header** and name it. Otherwise **By its body**
stores a webhook with the same bytes once.

## A sender that does not sign

With the verifier **None**, a source stores every request that reaches its URL. Its slug is all
that keeps others out: leave the slug empty when you create the source, so that Postfly makes
one that cannot be guessed, and keep the URL as you keep a password.
