import { describe, expect, test } from "vitest"

import document from "../api/openapi.json"
import type { components } from "../api/schema"
import {
  changesNothing,
  formOf,
  hasPlace,
  isSourceField,
  NEW_SOURCE,
  newSource,
  optionsOf,
  SOURCE_FIELDS,
  sourceChange,
  type SourceForm,
} from "./form"

type Source = components["schemas"]["SourceView"]

const source = (more: Partial<Source> = {}): Source => ({
  id: "0193a6b2-7c1e-7000-8000-1a2b3c4d5e6f",
  slug: "shop-orders",
  name: "Shop",
  verifier: "none",
  verifierConfig: {},
  secretSet: false,
  secretHint: null,
  dedupeMode: "provider_id",
  dedupeHeader: null,
  enabled: true,
  createdAt: "2026-12-17T10:00:00Z",
  updatedAt: "2026-12-17T10:00:00Z",
  ...more,
})

const typed = (more: Partial<SourceForm>): SourceForm => ({ ...NEW_SOURCE, ...more })

describe("the fields that the form has a place for", () => {
  test("are those that the API takes for a source, new or changed", () => {
    const { NewSource, SourceChange } = document.components.schemas

    expect([...SOURCE_FIELDS].sort()).toEqual(Object.keys(NewSource.properties).sort())
    expect([...SOURCE_FIELDS].sort()).toEqual(Object.keys(SourceChange.properties).sort())
  })

  test("are told from a field that the form does not have, and from none", () => {
    expect(isSourceField("slug")).toBe(true)
    expect(isSourceField("connectionIds")).toBe(false)
    expect(isSourceField(undefined)).toBe(false)
  })
})

describe("a place for what the API says about a field", () => {
  test("is there for the fields that are always on the screen", () => {
    for (const field of ["name", "slug", "verifier", "dedupeMode", "enabled"]) {
      expect(hasPlace(NEW_SOURCE, field), field).toBe(true)
    }
  })

  test("is there for the options of the verifiers that have some", () => {
    expect(hasPlace(typed({ verifier: "stripe" }), "verifierConfig")).toBe(true)
    expect(hasPlace(typed({ verifier: "hmac" }), "verifierConfig")).toBe(true)
    expect(hasPlace(typed({ verifier: "github" }), "verifierConfig")).toBe(false)
    expect(hasPlace(typed({ verifier: "none" }), "verifierConfig")).toBe(false)
  })

  test("is there for the secret of a verifier that checks a signature", () => {
    expect(hasPlace(typed({ verifier: "github" }), "secret")).toBe(true)
    expect(hasPlace(typed({ verifier: "none" }), "secret")).toBe(false)
  })

  test("is there for the dedupe header with the mode that has one", () => {
    expect(hasPlace(typed({ dedupeMode: "header" }), "dedupeHeader")).toBe(true)
    expect(hasPlace(typed({ dedupeMode: "body_hash" }), "dedupeHeader")).toBe(false)
  })

  test("is not there for a field that the form does not have, or for none", () => {
    expect(hasPlace(NEW_SOURCE, "connectionIds")).toBe(false)
    expect(hasPlace(NEW_SOURCE, undefined)).toBe(false)
  })
})

describe("the form of a new source", () => {
  test("starts with what the API gives a source by itself", () => {
    expect(newSource(typed({ name: "Shop" }))).toEqual({
      name: "Shop",
      enabled: true,
      verifier: "none",
      verifierConfig: {},
      dedupeMode: "provider_id",
    })
  })

  test("leaves the slug to Postfly unless one was typed", () => {
    expect(newSource(typed({ name: "Shop" }))).not.toHaveProperty("slug")
    expect(newSource(typed({ name: "Shop", slug: "shop-orders" })).slug).toBe("shop-orders")
  })

  test("sends what was typed as it was typed", () => {
    const body = newSource(typed({ name: " Shop ", slug: "Not A Slug", enabled: false }))

    expect(body.name).toBe(" Shop ")
    expect(body.slug).toBe("Not A Slug")
    expect(body.enabled).toBe(false)
  })

  test("sends the options of its verifier", () => {
    expect(newSource(typed({ verifier: "stripe", tolerance: "60" })).verifierConfig).toEqual({
      toleranceSeconds: 60,
    })
    expect(newSource(typed({ verifier: "hmac", hmacHeader: "X-Sig" })).verifierConfig).toEqual({
      header: "X-Sig",
      algorithm: "sha256",
      encoding: "hex",
    })
    // None for a verifier that the form has no fields for: the API says what it needs.
    expect(newSource(typed({ verifier: "shopify" })).verifierConfig).toEqual({})
  })

  test("sends the secret of a verifier that checks a signature", () => {
    const form = typed({ name: "Shop", verifier: "github", secret: "s3cret" })

    expect(newSource(form).secret).toBe("s3cret")
    expect(newSource({ ...form, secret: "" })).not.toHaveProperty("secret")
  })

  test("does not send a secret for a verifier that checks nothing", () => {
    const form = typed({ name: "Shop", verifier: "none", secret: "typed before" })

    expect(newSource(form)).not.toHaveProperty("secret")
  })

  test("names the dedupe header with the mode that has one, and with no other", () => {
    const header = typed({ name: "Shop", dedupeMode: "header", dedupeHeader: "X-Request-Id" })

    expect(newSource(header)).toMatchObject({ dedupeMode: "header", dedupeHeader: "X-Request-Id" })
    expect(newSource({ ...header, dedupeMode: "body_hash" })).not.toHaveProperty("dedupeHeader")
    // Nothing typed: the API says that the header is missing.
    expect(newSource({ ...header, dedupeHeader: "" })).not.toHaveProperty("dedupeHeader")
  })
})

describe("the options of a verifier", () => {
  test("are none for the verifiers that have none", () => {
    expect(optionsOf(typed({ verifier: "none", hmacHeader: "X-Signature" }))).toEqual({})
    expect(optionsOf(typed({ verifier: "github", tolerance: "60" }))).toEqual({})
  })

  test("are the tolerance of stripe, as a number", () => {
    expect(optionsOf(typed({ verifier: "stripe", tolerance: "60" }))).toEqual({
      toleranceSeconds: 60,
    })
    expect(optionsOf(typed({ verifier: "stripe", tolerance: " 60 " }))).toEqual({
      toleranceSeconds: 60,
    })
  })

  test("leave the tolerance to stripe's own while nothing is typed", () => {
    expect(optionsOf(typed({ verifier: "stripe", tolerance: "" }))).toEqual({})
  })

  test.each(["soon", "1.5", "1e3", "0x10", "12345678901234567890"])(
    "send a tolerance of %s as it was typed, for the API to refuse",
    (tolerance) => {
      expect(optionsOf(typed({ verifier: "stripe", tolerance }))).toEqual({
        toleranceSeconds: tolerance,
      })
    }
  )

  test("send a tolerance that is a whole number as one, whatever its sign", () => {
    expect(optionsOf(typed({ verifier: "stripe", tolerance: "-5" }))).toEqual({
      toleranceSeconds: -5,
    })
    expect(optionsOf(typed({ verifier: "stripe", tolerance: "0" }))).toEqual({
      toleranceSeconds: 0,
    })
  })

  test("are the four of hmac, without the ones that have nothing in them", () => {
    const hmac = typed({ verifier: "hmac", hmacHeader: "X-Signature" })

    expect(optionsOf(hmac)).toEqual({ header: "X-Signature", algorithm: "sha256", encoding: "hex" })
    expect(
      optionsOf({ ...hmac, hmacAlgorithm: "sha512", hmacEncoding: "base64", hmacPrefix: "v1=" })
    ).toEqual({ header: "X-Signature", algorithm: "sha512", encoding: "base64", prefix: "v1=" })
    // No header: the API says that one is required.
    expect(optionsOf({ ...hmac, hmacHeader: "" })).toEqual({ algorithm: "sha256", encoding: "hex" })
  })

  test("are unknown for a verifier that the form has no fields for", () => {
    expect(optionsOf(typed({ verifier: "shopify" }))).toBeUndefined()
  })
})

describe("the form of a source that there is", () => {
  test("has what the source has, and never a secret", () => {
    const stored = source({
      name: "Payments",
      slug: "payments",
      enabled: false,
      verifier: "stripe",
      verifierConfig: { toleranceSeconds: 60 },
      secretSet: true,
      secretHint: "9f2c",
      dedupeMode: "header",
      dedupeHeader: "X-Request-Id",
    })

    expect(formOf(stored)).toEqual({
      ...NEW_SOURCE,
      name: "Payments",
      slug: "payments",
      enabled: false,
      verifier: "stripe",
      tolerance: "60",
      dedupeMode: "header",
      dedupeHeader: "X-Request-Id",
    })
  })

  test("has the options of hmac in its fields", () => {
    const stored = source({
      verifier: "hmac",
      verifierConfig: { header: "X-Sig", algorithm: "sha1", encoding: "base64", prefix: "v0=" },
    })

    expect(formOf(stored)).toMatchObject({
      hmacHeader: "X-Sig",
      hmacAlgorithm: "sha1",
      hmacEncoding: "base64",
      hmacPrefix: "v0=",
    })
  })

  test("shows what hmac uses by itself for the options that the source does not name", () => {
    const stored = source({ verifier: "hmac", verifierConfig: { header: "X-Sig" } })

    expect(formOf(stored)).toMatchObject({ hmacAlgorithm: "sha256", hmacEncoding: "hex" })
    expect(formOf(stored).hmacPrefix).toBe("")
  })

  test("does not take the options of one verifier for those of another", () => {
    const stored = source({ verifier: "github", verifierConfig: { header: "X", prefix: "p" } })

    expect(formOf(stored)).toMatchObject({ hmacHeader: "", hmacPrefix: "", tolerance: "" })

    const other = source({ verifier: "hmac", verifierConfig: { header: "X", toleranceSeconds: 5 } })

    expect(formOf(other).tolerance).toBe("")
  })
})

describe("a change of a source", () => {
  const before = source({
    verifier: "hmac",
    verifierConfig: { header: "X-Signature" },
    secretSet: true,
    dedupeMode: "header",
    dedupeHeader: "X-Request-Id",
  })
  const form = formOf(before)

  test("names nothing while the form is what the source is", () => {
    expect(sourceChange(form, before)).toEqual({})
    expect(changesNothing(sourceChange(form, before))).toBe(true)
    expect(changesNothing({ name: "Other" })).toBe(false)
  })

  test("names the fields that were changed, and no others", () => {
    expect(sourceChange({ ...form, name: "Orders" }, before)).toEqual({ name: "Orders" })
    expect(sourceChange({ ...form, slug: "orders" }, before)).toEqual({ slug: "orders" })
    expect(sourceChange({ ...form, enabled: false }, before)).toEqual({ enabled: false })
    expect(sourceChange({ ...form, name: "Orders", enabled: false }, before)).toEqual({
      name: "Orders",
      enabled: false,
    })
  })

  test("names whether the source is enabled only when that changed, either way", () => {
    const off = source({ enabled: false })

    expect(sourceChange(formOf(off), off)).toEqual({})
    expect(sourceChange({ ...formOf(off), enabled: true }, off)).toEqual({ enabled: true })
    expect(sourceChange({ ...formOf(off), name: "Orders" }, off)).toEqual({ name: "Orders" })
  })

  test("sends a name that was emptied, for the API to refuse", () => {
    expect(sourceChange({ ...form, name: "" }, before)).toEqual({ name: "" })
  })

  test("leaves the secret alone unless a new one was typed", () => {
    expect(sourceChange(form, before)).not.toHaveProperty("secret")
    expect(sourceChange({ ...form, secret: "n3w" }, before)).toEqual({ secret: "n3w" })
  })

  test("replaces the options as a whole when one of them changed", () => {
    expect(sourceChange({ ...form, hmacPrefix: "sha256=" }, before)).toEqual({
      verifierConfig: {
        header: "X-Signature",
        algorithm: "sha256",
        encoding: "hex",
        prefix: "sha256=",
      },
    })
  })

  test("does not take what hmac uses by itself for a change", () => {
    // The source names no algorithm, the form shows sha256: that is no change.
    expect(sourceChange(form, before)).not.toHaveProperty("verifierConfig")
  })

  test("names another verifier with its options, even if it has none", () => {
    expect(sourceChange({ ...form, verifier: "github" }, before)).toEqual({
      verifier: "github",
      verifierConfig: {},
    })
    expect(sourceChange({ ...form, verifier: "stripe", tolerance: "60" }, before)).toEqual({
      verifier: "stripe",
      verifierConfig: { toleranceSeconds: 60 },
    })
    // Also from a verifier that had none either: the request says what the source is to be.
    const plain = source({ verifier: "none" })
    expect(sourceChange({ ...formOf(plain), verifier: "github" }, plain)).toEqual({
      verifier: "github",
      verifierConfig: {},
    })
  })

  test("does not send a secret with a change to the verifier that checks nothing", () => {
    expect(sourceChange({ ...form, verifier: "none", secret: "typed" }, before)).toEqual({
      verifier: "none",
      verifierConfig: {},
    })
  })

  test("names another dedupe mode, and the API takes the header away", () => {
    expect(sourceChange({ ...form, dedupeMode: "body_hash" }, before)).toEqual({
      dedupeMode: "body_hash",
    })
  })

  test("names another dedupe header", () => {
    expect(sourceChange({ ...form, dedupeHeader: "X-Id" }, before)).toEqual({
      dedupeHeader: "X-Id",
    })
  })

  test("names the header with a change to the dedupe mode that has one", () => {
    const plain = source()
    const next = { ...formOf(plain), dedupeMode: "header" as const, dedupeHeader: "X-Id" }

    expect(sourceChange(next, plain)).toEqual({ dedupeMode: "header", dedupeHeader: "X-Id" })
    // Nothing typed: the mode goes alone, and the API asks for the header.
    expect(sourceChange({ ...next, dedupeHeader: "" }, plain)).toEqual({ dedupeMode: "header" })
  })

  test("names the header again after the mode went away and came back", () => {
    // The source had the header with another mode before. The API took it away then.
    const stored = source({ dedupeMode: "body_hash", dedupeHeader: null })
    const next = { ...formOf(stored), dedupeMode: "header" as const, dedupeHeader: "X-Id" }

    expect(sourceChange(next, stored)).toEqual({ dedupeMode: "header", dedupeHeader: "X-Id" })
  })

  test("does not name a header that is the one of the source", () => {
    const next = { ...form, dedupeMode: "body_hash" as const }

    // The mode was changed and changed back: nothing is left to save.
    expect(sourceChange({ ...next, dedupeMode: "header" }, before)).toEqual({})
  })

  test("leaves the options of a verifier alone that the form has no fields for", () => {
    const stored = source({ verifier: "shopify", verifierConfig: { shop: "acme" } })

    expect(sourceChange({ ...formOf(stored), name: "Orders" }, stored)).toEqual({ name: "Orders" })
    // And names none for one that the form would change to.
    const change = sourceChange({ ...formOf(source()), verifier: "shopify" }, source())

    expect(Object.keys(change)).toEqual(["verifier"])
  })

  test("goes by the source as it was when the form was opened", () => {
    // Somebody renamed the source meanwhile. The form changed only whether it is enabled.
    const opened = source({ name: "Shop" })
    const edited = { ...formOf(opened), enabled: false }

    expect(sourceChange(edited, opened)).toEqual({ enabled: false })
  })
})
