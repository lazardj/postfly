import type { components } from "../api/schema"

type Source = Pick<components["schemas"]["SourceView"], "verifier" | "verifierConfig">

/**
 * The URL that the webhooks of a source are sent to.
 *
 * @param publicUrl the address of Postfly as the API says it, without a slash at its end
 */
export function ingestUrl(publicUrl: string, slug: string): string {
  return `${publicUrl}/in/${encodeURIComponent(slug)}`
}

/** The body of the request of every example. */
export const EXAMPLE_BODY = '{"hello":"world"}'

/** What stands in an example in the place of the secret, which no answer of the API has. */
export const SECRET_PLACEHOLDER = "the secret of this source"

/** A text as one word of a shell, whatever is in it. */
const quoted = (text: string) => `'${text.replaceAll("'", `'\\''`)}'`

/** The hashes of the `hmac` verifier, as `openssl dgst` calls them. */
const DIGESTS: Record<string, string> = { sha1: "-sha1", sha256: "-sha256", sha512: "-sha512" }

const text = (value: unknown) => (typeof value === "string" ? value : "")

/** A line that puts the HMAC of what `printf` writes into `SIGNATURE`. */
function signed(printf: string, digest: string, encoding: string): string {
  const hmac = `openssl dgst ${digest} -hmac "$SECRET"`
  return encoding === "base64"
    ? // Without line breaks: a long signature would be cut in two otherwise.
      `SIGNATURE=$(${printf} | ${hmac} -binary | openssl base64 -A)`
    : // `openssl` writes a name before the digest, and not the same one in every version.
      `SIGNATURE=$(${printf} | ${hmac} | sed 's/^.* //')`
}

/** The lines of a `curl` that sends the body with these headers. */
function curl(url: string, headers: string[], body: string): string[] {
  return [
    `curl -X POST ${quoted(url)} \\`,
    `  -H 'Content-Type: application/json' \\`,
    ...headers.map((header) => `  -H ${header} \\`),
    `  -d ${body}`,
  ]
}

/**
 * A request to try a source with, for a shell that has `curl`: one that the source stores.
 *
 * A source that checks a signature gets a request that is signed as its verifier expects,
 * with `openssl`, by a secret that whoever runs it puts in. The page cannot: no answer of the
 * API has the secret.
 *
 * @return the lines of the example, or `null` for a verifier that this app cannot sign for
 */
export function curlExample(url: string, source: Source): string | null {
  const start = [`SECRET=${quoted(SECRET_PLACEHOLDER)}`, `BODY=${quoted(EXAMPLE_BODY)}`]
  const body = `printf '%s' "$BODY"`
  switch (source.verifier) {
    case "none":
      return curl(url, [], quoted(EXAMPLE_BODY)).join("\n")
    case "github":
      return [
        ...start,
        signed(body, "-sha256", "hex"),
        ...curl(url, [`'X-Hub-Signature-256: sha256='"$SIGNATURE"`], '"$BODY"'),
      ].join("\n")
    case "stripe":
      return [
        ...start,
        "TIMESTAMP=$(date +%s)",
        // Stripe signs the time and the body, with a full stop between them.
        signed(`printf '%s.%s' "$TIMESTAMP" "$BODY"`, "-sha256", "hex"),
        ...curl(url, [`'Stripe-Signature: t='"$TIMESTAMP"',v1='"$SIGNATURE"`], '"$BODY"'),
      ].join("\n")
    case "hmac": {
      const options: Record<string, unknown> = source.verifierConfig
      const digest = DIGESTS[text(options.algorithm) || "sha256"]
      const header = text(options.header)
      if (digest === undefined || header === "") {
        return null
      }
      const name = quoted(`${header}: ${text(options.prefix)}`)
      return [
        ...start,
        signed(body, digest, text(options.encoding) || "hex"),
        ...curl(url, [`${name}"$SIGNATURE"`], '"$BODY"'),
      ].join("\n")
    }
    default:
      return null
  }
}
