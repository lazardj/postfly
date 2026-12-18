import type { components } from "../api/schema"

export type DedupeMode = components["schemas"]["DedupeMode"]

/**
 * The verifiers that Postfly has, in the order in which a form offers them. The API takes the
 * name of a verifier as a text, so the list is written here, and `verifiers.test.ts` holds it
 * against the verifiers of the backend.
 */
export const VERIFIERS = ["none", "github", "stripe", "hmac"] as const

export type Verifier = (typeof VERIFIERS)[number]

const NAMES: Record<Verifier, string> = {
  none: "None",
  github: "GitHub",
  stripe: "Stripe",
  hmac: "HMAC",
}

export const isVerifier = (value: string): value is Verifier =>
  (VERIFIERS as readonly string[]).includes(value)

/**
 * What a verifier is called on the screen. One that this app does not know keeps the name that
 * the API has for it.
 */
export function verifierName(verifier: string): string {
  return isVerifier(verifier) ? NAMES[verifier] : verifier
}

/** Whether a verifier checks a signature. A source with such a verifier needs a secret. */
export function checksSignature(verifier: string): boolean {
  return verifier !== "none"
}

/** The hashes that the `hmac` verifier can use. The first is the one it uses by itself. */
export const HMAC_ALGORITHMS = ["sha256", "sha1", "sha512"] as const

export const ALGORITHM_NAMES: Record<(typeof HMAC_ALGORITHMS)[number], string> = {
  sha256: "SHA-256",
  sha1: "SHA-1",
  sha512: "SHA-512",
}

/** The ways in which the `hmac` verifier reads a signature. The first is its own choice. */
export const HMAC_ENCODINGS = ["hex", "base64"] as const

export const ENCODING_NAMES: Record<(typeof HMAC_ENCODINGS)[number], string> = {
  hex: "Hex",
  base64: "Base64",
}

/** How far the timestamp of a Stripe webhook may be from the current time, in seconds. */
export const STRIPE_TOLERANCE = 300

/** The dedupe modes, in the order in which a form offers them. */
export const DEDUPE_MODES = [
  "provider_id",
  "body_hash",
  "header",
  "none",
] as const satisfies readonly DedupeMode[]

/** What a dedupe mode is called, and what a source knows a webhook by with it. */
export const DEDUPE_NOTES: Record<DedupeMode, { name: string; means: string }> = {
  provider_id: {
    name: "By the provider's id",
    means:
      "A webhook is known by the id that its provider gives it: the X-GitHub-Delivery header" +
      " of GitHub, the id of a Stripe event. The verifiers HMAC and None know no such id, so" +
      " with them nothing is recognized.",
  },
  body_hash: {
    name: "By its body",
    means: "Two webhooks with the same bytes are one.",
  },
  header: {
    name: "By a header",
    means: "A webhook is known by the value of a header that you name, such as X-Request-Id.",
  },
  none: {
    name: "Not at all",
    means: "Every request is a new event.",
  },
}
