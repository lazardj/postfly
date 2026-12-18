import { describe, expect, test } from "vitest"

import { curlExample, EXAMPLE_BODY, ingestUrl, SECRET_PLACEHOLDER } from "./example"

const URL = "https://postfly.example.test/in/shop-orders"

describe("the URL of a source", () => {
  test("is the address of Postfly, /in/ and the slug", () => {
    expect(ingestUrl("https://postfly.example.test", "shop-orders")).toBe(URL)
  })

  test("has a slug with anything else in it as a URL has it", () => {
    expect(ingestUrl("https://postfly.example.test", "a b/c?d")).toBe(
      "https://postfly.example.test/in/a%20b%2Fc%3Fd"
    )
  })

  test("keeps the port and the path of an address that has them", () => {
    expect(ingestUrl("http://localhost:8080", "a1b2c3")).toBe("http://localhost:8080/in/a1b2c3")
    expect(ingestUrl("https://example.test/postfly", "a1b2c3")).toBe(
      "https://example.test/postfly/in/a1b2c3"
    )
  })
})

describe("the request to try a source with", () => {
  test("is one line of curl for a source that checks nothing", () => {
    expect(curlExample(URL, { verifier: "none", verifierConfig: {} })).toBe(
      [
        `curl -X POST '${URL}' \\`,
        `  -H 'Content-Type: application/json' \\`,
        `  -d '{"hello":"world"}'`,
      ].join("\n")
    )
  })

  test("is signed as GitHub signs", () => {
    expect(curlExample(URL, { verifier: "github", verifierConfig: {} })).toBe(
      [
        `SECRET='the secret of this source'`,
        `BODY='{"hello":"world"}'`,
        `SIGNATURE=$(printf '%s' "$BODY" | openssl dgst -sha256 -hmac "$SECRET" | sed 's/^.* //')`,
        `curl -X POST '${URL}' \\`,
        `  -H 'Content-Type: application/json' \\`,
        `  -H 'X-Hub-Signature-256: sha256='"$SIGNATURE" \\`,
        `  -d "$BODY"`,
      ].join("\n")
    )
  })

  test("is signed as Stripe signs, with the time", () => {
    expect(curlExample(URL, { verifier: "stripe", verifierConfig: { toleranceSeconds: 60 } })).toBe(
      [
        `SECRET='the secret of this source'`,
        `BODY='{"hello":"world"}'`,
        `TIMESTAMP=$(date +%s)`,
        `SIGNATURE=$(printf '%s.%s' "$TIMESTAMP" "$BODY" | ` +
          `openssl dgst -sha256 -hmac "$SECRET" | sed 's/^.* //')`,
        `curl -X POST '${URL}' \\`,
        `  -H 'Content-Type: application/json' \\`,
        `  -H 'Stripe-Signature: t='"$TIMESTAMP"',v1='"$SIGNATURE" \\`,
        `  -d "$BODY"`,
      ].join("\n")
    )
  })

  test("is signed in the header of an hmac source, as that source is set up by itself", () => {
    const example = curlExample(URL, { verifier: "hmac", verifierConfig: { header: "X-Sig" } })

    expect(example?.split("\n")).toEqual([
      `SECRET='the secret of this source'`,
      `BODY='{"hello":"world"}'`,
      `SIGNATURE=$(printf '%s' "$BODY" | openssl dgst -sha256 -hmac "$SECRET" | sed 's/^.* //')`,
      `curl -X POST '${URL}' \\`,
      `  -H 'Content-Type: application/json' \\`,
      `  -H 'X-Sig: '"$SIGNATURE" \\`,
      `  -d "$BODY"`,
    ])
  })

  test("goes by the hash, the encoding and the prefix of an hmac source", () => {
    const verifierConfig = {
      header: "X-Signature",
      algorithm: "sha512",
      encoding: "base64",
      prefix: "v1=",
    }
    const lines = curlExample(URL, { verifier: "hmac", verifierConfig })?.split("\n")

    expect(lines?.[2]).toBe(
      `SIGNATURE=$(printf '%s' "$BODY" | ` +
        `openssl dgst -sha512 -hmac "$SECRET" -binary | openssl base64 -A)`
    )
    expect(lines?.[5]).toBe(`  -H 'X-Signature: v1='"$SIGNATURE" \\`)
  })

  test.each(["sha1", "sha256", "sha512"])("signs with %s", (algorithm) => {
    const verifierConfig = { header: "X-Sig", algorithm }

    expect(curlExample(URL, { verifier: "hmac", verifierConfig })).toContain(
      `openssl dgst -${algorithm} -hmac`
    )
  })

  test("leaves nothing of a header or a prefix to the shell", () => {
    // A header can have these characters in its name, and a prefix any.
    const verifierConfig = { header: "X-$(id)-`id`-it's", prefix: `"$HOME';id;'` }
    const lines = curlExample(URL, { verifier: "hmac", verifierConfig })?.split("\n")

    expect(lines?.[5]).toBe("  -H 'X-$(id)-`id`-it'\\''s: \"$HOME'\\'';id;'\\'''\"$SIGNATURE\" \\")
  })

  test("leaves nothing of an address to the shell", () => {
    const example = curlExample("http://localhost:8080/it's/in/abc", {
      verifier: "none",
      verifierConfig: {},
    })

    expect(example).toContain("curl -X POST 'http://localhost:8080/it'\\''s/in/abc' \\")
  })

  test("is none for an hmac source whose options name no header", () => {
    expect(curlExample(URL, { verifier: "hmac", verifierConfig: {} })).toBeNull()
  })

  test("is none for an hmac source with a hash that the example cannot make", () => {
    const verifierConfig = { header: "X-Sig", algorithm: "md5" }

    expect(curlExample(URL, { verifier: "hmac", verifierConfig })).toBeNull()
  })

  test("is none for a verifier that the app does not know", () => {
    expect(curlExample(URL, { verifier: "shopify", verifierConfig: {} })).toBeNull()
  })

  test("says where the secret goes, and what is sent", () => {
    expect(SECRET_PLACEHOLDER).toBe("the secret of this source")
    expect(JSON.parse(EXAMPLE_BODY)).toEqual({ hello: "world" })
  })
})
