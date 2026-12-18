import { readdirSync, readFileSync } from "node:fs"

import { describe, expect, test } from "vitest"

import document from "../api/openapi.json"
import {
  ALGORITHM_NAMES,
  checksSignature,
  DEDUPE_MODES,
  DEDUPE_NOTES,
  ENCODING_NAMES,
  HMAC_ALGORITHMS,
  HMAC_ENCODINGS,
  isVerifier,
  STRIPE_TOLERANCE,
  verifierName,
  VERIFIERS,
} from "./verifiers"

const BACKEND = new URL("../../../../backend/src/main/java/org/postfly/sources/", import.meta.url)
const java = (file: string) => readFileSync(new URL(file, BACKEND), "utf8")

/** What comes after a word in a Java file, up to the end of its statement or block. */
const after = (text: string, word: string, end: string) => {
  const from = text.indexOf(word)
  expect(from, word).toBeGreaterThan(-1)
  return text.slice(from, text.indexOf(end, from))
}

describe("the verifiers of the app", () => {
  test("are those of the backend, each by the name that the API takes", () => {
    const names = readdirSync(new URL("verify/", BACKEND))
      .filter((file) => file.endsWith("Verifier.java") && file !== "SignatureVerifier.java")
      .map((file) => /String name\(\) \{\s*return "([^"]+)"/.exec(java(`verify/${file}`))?.[1])

    expect(names).toHaveLength(4)
    expect([...VERIFIERS].sort()).toEqual([...names].sort())
  })

  test("have a name for the screen", () => {
    expect(VERIFIERS.map(verifierName)).toEqual(["None", "GitHub", "Stripe", "HMAC"])
  })

  test("leave a verifier that the app does not know with its name of the API", () => {
    expect(isVerifier("shopify")).toBe(false)
    expect(verifierName("shopify")).toBe("shopify")
  })

  test("check a signature, all but the one that checks nothing", () => {
    expect(VERIFIERS.filter(checksSignature)).toEqual(["github", "stripe", "hmac"])
    // A verifier that the app does not know is taken for one that does.
    expect(checksSignature("shopify")).toBe(true)
  })
})

describe("the options of the hmac verifier", () => {
  test("have the hashes of the backend, its own choice first", () => {
    const hmac = java("verify/Hmac.java")
    const hashes = [...after(hmac, "enum Algorithm", ";").matchAll(/\b(SHA\d+)\(/g)].map((match) =>
      match[1]?.toLowerCase()
    )

    expect([...HMAC_ALGORITHMS].sort()).toEqual(hashes.sort())
    expect(java("verify/HmacVerifier.java")).toContain("Hmac.Algorithm.SHA256)")
    expect(HMAC_ALGORITHMS[0]).toBe("sha256")
    expect(Object.keys(ALGORITHM_NAMES).sort()).toEqual([...HMAC_ALGORITHMS].sort())
    expect(HMAC_ALGORITHMS.map((hash) => ALGORITHM_NAMES[hash])).toEqual([
      "SHA-256",
      "SHA-1",
      "SHA-512",
    ])
  })

  test("have the encodings of the backend, its own choice first", () => {
    const verifier = java("verify/HmacVerifier.java")
    const encodings = after(verifier, "enum Encoding", "}")
      .split("{")[1]
      ?.split(",")
      .map((name) => name.trim().toLowerCase())

    expect([...HMAC_ENCODINGS].sort()).toEqual(encodings?.sort())
    expect(verifier).toContain("Encoding.HEX)")
    expect(HMAC_ENCODINGS[0]).toBe("hex")
    expect(Object.keys(ENCODING_NAMES).sort()).toEqual([...HMAC_ENCODINGS].sort())
    expect(HMAC_ENCODINGS.map((encoding) => ENCODING_NAMES[encoding])).toEqual(["Hex", "Base64"])
  })
})

describe("the tolerance of the stripe verifier", () => {
  test("is the one that the backend has by itself", () => {
    expect(java("verify/StripeVerifier.java")).toContain(
      `DEFAULT_TOLERANCE_SECONDS = ${STRIPE_TOLERANCE};`
    )
  })
})

describe("the dedupe modes", () => {
  test("are those of the API, each with a name and what it means", () => {
    const modes = document.components.schemas.DedupeMode.enum

    expect([...DEDUPE_MODES].sort()).toEqual([...modes].sort())
    for (const mode of DEDUPE_MODES) {
      expect(DEDUPE_NOTES[mode].name).not.toBe("")
      expect(DEDUPE_NOTES[mode].means).toMatch(/\.$/)
    }
  })

  test("start with the one that a new source has by itself", () => {
    expect(java("Source.java")).toMatch(/dedupeMode = DedupeMode\.PROVIDER_ID/)
    expect(DEDUPE_MODES[0]).toBe("provider_id")
  })
})
