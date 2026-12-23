---
title: Adding a verifier
description: How to add a verifier for another provider, with one class and its tests in the backend
  and a few lines in the web app.
---

# Adding a verifier

A verifier checks that a webhook really comes from the provider that a source expects. Postfly
has four: `none`, `hmac`, `github` and `stripe`. This guide shows how to add one for another
provider.

A new verifier is one class and its tests in the backend, where nothing else has to change,
and a few lines in the web app, which offers the verifier in the form of a source.

## Do you need one?

Many providers sign the request body with an HMAC and send the result in one header. The `hmac`
verifier already covers them. On the source, set the header name, the algorithm, the encoding
and, if there is one, the prefix. To recognize a webhook that is sent twice, set the source's
dedupe mode to `header` and name the header that carries the provider's id.

Write a verifier when that is not enough:

- The signature covers more than the body, for example a timestamp or the URL.
- The signature header has a format of its own, with several values in it.
- Old requests must be rejected by their timestamp.
- The provider's id for a webhook is in the body, not in a header.

## The example

The steps below add a verifier for an imaginary provider called Acme. Its documentation says:

- Every request has an `Acme-Timestamp` header: the time it was sent, in seconds since 1970.
- The `Acme-Signature` header is `v1=` and then the hex HMAC-SHA256 of the timestamp, a colon
  and the request body. The key is the endpoint's secret.
- A request that is more than five minutes old should be rejected.
- The `Acme-Event-Id` header identifies the event. A retry has the same id.

## 1. Read the provider's documentation

Work from the provider's current documentation, not from memory and not from another project's
code. Find out:

- what exactly is signed, and how the parts are joined
- the hash algorithm, and what the key is
- which header carries the signature and how it is written: hex or Base64, with or without a
  prefix
- whether there is a timestamp, and how old a request may be
- what identifies a webhook, so that a retry can be recognized
- whether the provider publishes test values: a secret, a body and the signature they give

Put a link to that documentation into the comment of the class.

## 2. Write the verifier

Create `backend/src/main/java/org/postfly/sources/verify/AcmeVerifier.java`:

```java
package org.postfly.sources.verify;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * Verifies webhooks from Acme.
 *
 * <p>Acme sends the time of the request in {@code Acme-Timestamp}, and {@code Acme-Signature:
 * v1=<hex>}. The signature is the HMAC-SHA256 of the timestamp, a colon and the request body, with
 * the endpoint's secret as the key. A request that is more than five minutes old is rejected.
 *
 * <p>The {@code Acme-Event-Id} header identifies an event. A retry has the same id.
 *
 * @see <a href="https://docs.acme.example/webhooks">Acme's webhook documentation</a>
 */
@Component
class AcmeVerifier implements SignatureVerifier {

    private static final String TIMESTAMP_HEADER = "Acme-Timestamp";
    private static final String SIGNATURE_HEADER = "Acme-Signature";
    private static final String EVENT_ID_HEADER = "Acme-Event-Id";
    private static final String SIGNATURE_PREFIX = "v1=";
    private static final long TOLERANCE_SECONDS = 300;
    private static final byte[] COLON = {':'};

    private final Clock clock;

    AcmeVerifier(Clock clock) {
        this.clock = clock;
    }

    @Override
    public String name() {
        return "acme";
    }

    @Override
    public VerificationResult verify(WebhookRequest request, byte[] secret, JsonNode config) {
        if (secret == null || secret.length == 0) {
            return VerificationResult.rejected("The source has no signing secret");
        }
        Optional<String> timestamp = request.header(TIMESTAMP_HEADER).map(String::strip);
        Optional<String> signature = request.header(SIGNATURE_HEADER).map(String::strip);
        if (timestamp.isEmpty() || signature.isEmpty()) {
            return VerificationResult.rejected(
                    "The Acme-Timestamp or the Acme-Signature header is missing");
        }
        if (!signature.get().startsWith(SIGNATURE_PREFIX)) {
            return VerificationResult.rejected("The Acme-Signature header is not well formed");
        }
        Optional<byte[]> provided =
                Hmac.parseHex(signature.get().substring(SIGNATURE_PREFIX.length()));
        // The timestamp goes in as the text that was sent, not as the number it stands for.
        byte[] expected =
                Hmac.compute(
                        Hmac.Algorithm.SHA256,
                        secret,
                        timestamp.get().getBytes(StandardCharsets.ISO_8859_1),
                        COLON,
                        request.body());
        if (provided.isEmpty() || !Hmac.matches(expected, provided.get())) {
            return VerificationResult.rejected(
                    "The signature in the Acme-Signature header does not match");
        }
        // The signature matched, so the timestamp is the one Acme sent. Now check its age.
        long age;
        try {
            age = clock.instant().getEpochSecond() - Long.parseLong(timestamp.get());
        } catch (NumberFormatException e) {
            return VerificationResult.rejected("The Acme-Timestamp header is not a number");
        }
        if (age > TOLERANCE_SECONDS || age < -TOLERANCE_SECONDS) {
            return VerificationResult.rejected(
                    "The Acme-Timestamp header is more than 300 seconds from the current time");
        }
        return VerificationResult.verified();
    }

    @Override
    public Optional<String> providerEventId(WebhookRequest request) {
        return request.header(EVENT_ID_HEADER);
    }

    @Override
    public List<String> signatureHeaders(JsonNode config) {
        return List.of(SIGNATURE_HEADER);
    }
}
```

What the parts do:

- **`@Component`** is the registration. `VerifierRegistry` collects every `SignatureVerifier`
  in the application and finds this one by its name. There is no list to add it to.
- **`name()`** is the value of a source's `verifier` field. Use the provider's name in lowercase.
- **`verify`** gets the request, the source's secret and the source's options. It returns
  `VerificationResult.verified()` or `VerificationResult.rejected(reason)`.
- **`providerEventId`** returns the provider's id for the webhook. A source whose dedupe mode
  is `provider_id` stores a webhook with a known id only once. Leave the method out if the
  provider has no such id.
- **`signatureHeaders`** names the headers that carry a signature. The API shows such a header
  of an event by its name and leaves its value out, for the events of a source with this
  verifier. Name every header with a signature in it, also one of an older scheme that
  `verify` does not go by. A verifier without this method has its signatures shown.
- **`checkConfig`** is not in the example, because Acme has no options. See
  [Options](#options) for a verifier that has some.

What you can use:

| Code | What it gives you |
|---|---|
| `request.header(name)` | The first value of a header. The case of the name does not matter. |
| `request.headerValues(name)` | Every value of a header, in the order sent. |
| `request.body()` | The exact bytes of the body. Do not change the array. |
| `Hmac.compute(algorithm, key, parts...)` | The HMAC of the parts, joined in the order given. |
| `Hmac.parseHex(text)`, `Hmac.parseBase64(text)` | The bytes of a signature, or empty if the text is not well formed. |
| `Hmac.matches(expected, provided)` | A comparison in constant time. |
| A `Clock` constructor parameter | The current time. Tests pass a fixed clock. |

A header value is text with one character for each byte that was sent. To get those bytes
back, for example to put a header value into the signed text, call
`getBytes(StandardCharsets.ISO_8859_1)`.

### Rules

- **Verify the bytes that were sent.** Compute the signature over `request.body()` as it is.
  Never parse the body and write it out again first: the result is rarely the same bytes.
- **Compare in constant time.** Use `Hmac.matches`, never `equals` or `Arrays.equals`. Otherwise
  the time a comparison takes tells an attacker how much of a forged signature is right.
- **Reject when the source has no secret.** Without a secret nothing can be checked.
- **Check the signature first.** Until it matches, everything in the request may come from an
  attacker. Only then look at the timestamp or other signed values.
- **Accept only the scheme you verify.** Ignore other entries in a signature header. Do not
  fall back to an older, weaker scheme.
- **Return, do not throw.** A request that fails the check gets `rejected(...)`. An exception
  becomes a `500` response.
- **Keep the reason clean.** The reason of a rejection is written to the log. Build it from
  fixed text and the source's options. Never put the secret, a signature or any text from the
  request into it.
- **No network calls and no state.** One instance verifies requests on many threads at once,
  and the ingest path makes no outbound calls.
- **Read the time from the `Clock`**, never from `Instant.now()`, so that tests can set it.

### Options

A verifier can have options, which a source keeps in its verifier config. `verify` gets them
as the `config` parameter, a JSON object that may be empty or `null`. Name options in
camelCase.

The Acme verifier has none, and needs nothing for that: a source with a verifier that does not
override `checkConfig` is saved with empty options only.

A verifier with options checks them in two places. `StripeVerifier` shows both with its
`toleranceSeconds` option.

- **`checkConfig`** runs when someone saves a source through the API, so that a mistake shows
  at once and not as webhooks that are rejected later. Check every option in it:
  - Start with `VerifierOptions.allowOnly(this, config, "toleranceSeconds")`, which names the
    options that the verifier has. It refuses any other option, which is most often a
    misspelled one.
  - For an option with a value that cannot be used, throw
    `VerifierOptions.cannotUse(this, "\"toleranceSeconds\" must be a whole number of at least 1")`.
  - The message is shown to the person who saves the source. Say what is wrong in fixed text,
    and never repeat a value in it.
- **`verify`** still has to cope with options that are wrong, because a row can reach the
  database in other ways. Reject the request then, with a reason that starts with
  `The acme verifier is not configured correctly:`.

### The provider's id

`providerEventId` is called after `verify` has accepted the request, and only for sources that
deduplicate by provider id. Return an empty result when the request has no id, and do not
throw. If the id is in the body, read only as far as you need. `StripeVerifier` reads the
top-level `id` of a JSON body without building the whole document in memory.

## 3. Make a fixture

A fixture is a request body exactly as the provider sends it, together with a secret and the
signature that belongs to them. The signature must not come from the code you are testing.
Take it from one of these, best first:

1. **Test values that the provider publishes.** GitHub does, and `GitHubVerifierTests` uses them.
2. **A real webhook that you captured.** It usually contains personal data and was signed with
   a real secret, so replace both. The signature no longer fits then: sign again as in 3.
3. **A body in the provider's format that you sign with OpenSSL,** following the steps in the
   provider's documentation.

For Acme, run this in `backend/`:

```sh
mkdir -p src/test/resources/fixtures/acme
printf '%s' '{"id":"evt_1042","type":"order.created","data":{"total":"19.90"}}' \
  > src/test/resources/fixtures/acme/order.created.json
{ printf '%s:' 1772442942; cat src/test/resources/fixtures/acme/order.created.json; } \
  | openssl dgst -sha256 -hmac 'acme-fixture-secret'
```

The last command prints the signature:
`70cd87165d3ef0c66238af619a5984c6de86e6ec173588568336a02b8b5a081f`.

Fixture files are compared byte for byte:

- Do not reformat them, and do not let an editor add a newline at the end.
- Git leaves their line endings alone. The `.gitattributes` file sees to that for everything
  below `fixtures/`.
- Never commit a real secret. Use a made-up one that does not look real, such as
  `acme-fixture-secret`. Secret scanners block pushes that contain something shaped like a
  real key.

## 4. Write the tests

Create `backend/src/test/java/org/postfly/sources/verify/AcmeVerifierTests.java`:

```java
package org.postfly.sources.verify;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.postfly.Fixtures;
import org.postfly.common.Header;

/**
 * The signature of the fixture was made with OpenSSL, as Acme's documentation describes:
 *
 * <pre>{@code
 * { printf '%s:' 1772442942; cat order.created.json; } | openssl dgst -sha256 -hmac "$SECRET"
 * }</pre>
 */
class AcmeVerifierTests {

    private static final byte[] SECRET = "acme-fixture-secret".getBytes(StandardCharsets.UTF_8);
    private static final byte[] BODY = Fixtures.bytes("acme/order.created.json");
    private static final long TIMESTAMP = 1772442942L;
    private static final String SIGNATURE_HEX =
            "70cd87165d3ef0c66238af619a5984c6de86e6ec173588568336a02b8b5a081f";
    private static final String SIGNATURE = "v1=" + SIGNATURE_HEX;

    @Test
    void acceptsTheFixture() {
        assertThat(verify(TIMESTAMP + 2, BODY, SECRET, SIGNATURE).isVerified()).isTrue();
    }

    @Test
    void rejectsABodyThatWasChanged() {
        byte[] tampered =
                new String(BODY, StandardCharsets.UTF_8)
                        .replace("19.90", "0.01")
                        .getBytes(StandardCharsets.UTF_8);

        assertThat(verify(TIMESTAMP + 2, tampered, SECRET, SIGNATURE).accepted()).isFalse();
    }

    @Test
    void rejectsASignatureMadeWithAnotherSecret() {
        byte[] other = "another-secret".getBytes(StandardCharsets.UTF_8);

        assertThat(verify(TIMESTAMP + 2, BODY, other, SIGNATURE).accepted()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "v1=", "v1=not-hex", SIGNATURE_HEX, "v0=" + SIGNATURE_HEX})
    void rejectsASignatureThatIsNotWellFormed(String signature) {
        assertThat(verify(TIMESTAMP + 2, BODY, SECRET, signature).accepted()).isFalse();
    }

    @Test
    void rejectsARequestWithoutTheHeaders() {
        WebhookRequest request = new WebhookRequest(List.of(), BODY);

        assertThat(verifierAt(TIMESTAMP).verify(request, SECRET, null).accepted()).isFalse();
    }

    @ParameterizedTest
    @NullAndEmptySource
    void rejectsEverythingWhenTheSourceHasNoSecret(byte[] secret) {
        assertThat(verify(TIMESTAMP + 2, BODY, secret, SIGNATURE).accepted()).isFalse();
    }

    @Test
    void acceptsARequestUpToFiveMinutesOldAndRejectsAnOlderOne() {
        assertThat(verify(TIMESTAMP + 300, BODY, SECRET, SIGNATURE).isVerified()).isTrue();
        assertThat(verify(TIMESTAMP + 301, BODY, SECRET, SIGNATURE).accepted()).isFalse();
    }

    @Test
    void eventIdIsTheProviderEventId() {
        AcmeVerifier verifier = verifierAt(TIMESTAMP);

        assertThat(verifier.providerEventId(request(BODY, SIGNATURE))).contains("evt_1042");
        assertThat(verifier.providerEventId(new WebhookRequest(List.of(), BODY))).isEmpty();
    }

    @Test
    void namesTheHeaderThatCarriesTheSignature() {
        assertThat(verifierAt(TIMESTAMP).signatureHeaders(null)).containsExactly("Acme-Signature");
    }

    private static VerificationResult verify(
            long now, byte[] body, byte[] secret, String signature) {
        return verifierAt(now).verify(request(body, signature), secret, null);
    }

    private static AcmeVerifier verifierAt(long epochSecond) {
        return new AcmeVerifier(Clock.fixed(Instant.ofEpochSecond(epochSecond), ZoneOffset.UTC));
    }

    private static WebhookRequest request(byte[] body, String signature) {
        return new WebhookRequest(
                List.of(
                        new Header("Acme-Timestamp", Long.toString(TIMESTAMP)),
                        new Header("Acme-Signature", signature),
                        new Header("Acme-Event-Id", "evt_1042")),
                body);
    }
}
```

The tests of every verifier cover at least these cases:

- The fixture is accepted.
- A changed body is rejected.
- A signature made with another secret is rejected.
- A request without the signature header is rejected.
- Signature values that are not well formed are rejected.
- A source without a secret rejects everything.
- If there is a timestamp: a request just inside the tolerance is accepted, and one just
  outside is rejected.
- The provider's id is found, and a request without one has none.
- The headers that carry a signature are named.
- If there are options: `checkConfig` takes the options that can be used, and refuses the
  others with a message that does not repeat a value. Add these cases to
  `VerifierConfigCheckTests`, next to those of the other verifiers.

Then extend two tests that already exist:

- **`VerifierRegistryIntegrationTests`:** add the new name to the list. This shows that the
  application picks the verifier up. The class also asks every verifier for the headers that
  carry its signature, and fails for one that names none. A verifier that needs options to
  name one gets some there (`OPTIONS`).
- **`ProviderWebhookTests`** (in the `ingest` package): add cases that send the webhook to the
  real HTTP endpoint. Copy the GitHub cases: a signed request is stored as verified under the
  provider's id, the same request again is a duplicate, and a changed body gets `401`. The
  running application uses the real time. If your verifier checks a timestamp, sign the
  request in the test with the current time, as the Stripe cases do.

## 5. Add it to the web app

The API takes the name of a verifier as a text, so the web app has a list of its own of the
verifiers that it offers. A test of the web app compares that list with the verifier classes
of the backend, and fails until the new one is there. All paths below are in `apps/web/`.

- **`lib/sources/verifiers.ts`:** add the name to `VERIFIERS`, and what the verifier is called
  on the screen to `NAMES`. `verifiers.test.ts` counts the verifiers of the backend, so change
  the number there.
- **`components/sources/verifier-notes.tsx`:** say in a few sentences what to set up at the
  provider and what Postfly checks. The type asks for these words.
- **If the verifier has options:** give them fields in `components/sources/source-fields.tsx`
  and a place in `lib/sources/form.ts` (`SourceForm`, `formOf`, `optionsOf` and `hasPlace`),
  as the `toleranceSeconds` of the Stripe verifier has. The form has no rules about what a
  value must be like: it sends what was typed and shows what `checkConfig` says about it.
- **`lib/sources/example.ts`:** the page of a source has a request to try the source with.
  Add a case to `curlExample` that signs the request as the provider does, with `openssl`,
  and a case with the exact text to `example.test.ts`. Then add the verifier to the test in
  `e2e/sources.spec.ts` that runs every example against a real Postfly and expects the event
  to be stored as verified. A verifier without a case gets a page that says that Postfly has
  no example for it.

## 6. Run the checks

In `backend/`, with JDK 25 and Docker running:

```sh
./mvnw spotless:apply
./mvnw verify
```

The first command formats the code. The second compiles it, runs every test and checks the
formatting. It must pass.

At the repository root, for the web app:

```sh
pnpm format
pnpm exec turbo run lint typecheck test build
pnpm --filter web e2e
```

The last command runs the tests that take a browser. It needs JDK 25 and Docker too.

## 7. Open the pull request

- One pull request for the verifier, with a commit message such as
  `feat: add the Acme verifier`, signed off with `git commit -s`.
- Link the provider's documentation in the description.
- Say where the fixture's signature comes from: the provider's test values or OpenSSL.
