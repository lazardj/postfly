import type { components } from "../api/schema"
import { checksSignature, type DedupeMode, HMAC_ALGORITHMS, HMAC_ENCODINGS } from "./verifiers"

type Source = components["schemas"]["SourceView"]
type NewSource = components["schemas"]["NewSource"]
type SourceChange = components["schemas"]["SourceChange"]
type Options = Record<string, unknown>

/**
 * What the form of a source has in its fields, as it was typed. The options of each verifier
 * have fields of their own, so that those of one stay while another is tried.
 */
export interface SourceForm {
  name: string
  /** Nothing for a new source means: a random one. */
  slug: string
  enabled: boolean
  verifier: string
  /** The `toleranceSeconds` of the `stripe` verifier. Nothing means: its own. */
  tolerance: string
  hmacHeader: string
  hmacAlgorithm: string
  hmacEncoding: string
  hmacPrefix: string
  /** A new secret. Nothing means: none for a new source, and the one that there is otherwise. */
  secret: string
  dedupeMode: DedupeMode
  dedupeHeader: string
}

/**
 * The fields of a source that a request can name, and that the API names when it refuses one.
 * The form has a place for what the API says about each.
 */
export const SOURCE_FIELDS = [
  "name",
  "slug",
  "verifier",
  "verifierConfig",
  "secret",
  "dedupeMode",
  "dedupeHeader",
  "enabled",
] as const satisfies readonly (keyof NewSource)[]

export type SourceField = (typeof SOURCE_FIELDS)[number]

/** Whether the API named a field that the form has a place for. */
export function isSourceField(field: string | undefined): field is SourceField {
  return (SOURCE_FIELDS as readonly (string | undefined)[]).includes(field)
}

/**
 * Whether the form has a field on the screen for what the API says about `field`. The options
 * of a verifier, the secret and the dedupe header are there only with what they belong to.
 */
export function hasPlace(form: SourceForm, field: string | undefined): field is SourceField {
  if (!isSourceField(field)) {
    return false
  }
  switch (field) {
    case "verifierConfig":
      return form.verifier === "stripe" || form.verifier === "hmac"
    case "secret":
      return checksSignature(form.verifier)
    case "dedupeHeader":
      return form.dedupeMode === "header"
    default:
      return true
  }
}

/** The form of a source that does not exist yet. */
export const NEW_SOURCE: SourceForm = {
  name: "",
  slug: "",
  enabled: true,
  verifier: "none",
  tolerance: "",
  hmacHeader: "",
  hmacAlgorithm: HMAC_ALGORITHMS[0],
  hmacEncoding: HMAC_ENCODINGS[0],
  hmacPrefix: "",
  secret: "",
  dedupeMode: "provider_id",
  dedupeHeader: "",
}

const textOf = (value: unknown, otherwise = "") =>
  typeof value === "string" || typeof value === "number" ? String(value) : otherwise

/** The form of a source as the API has it. The secret is never there to show. */
export function formOf(source: Source): SourceForm {
  const options: Options = source.verifierConfig
  const stripe = source.verifier === "stripe"
  const hmac = source.verifier === "hmac"
  return {
    name: source.name,
    slug: source.slug,
    enabled: source.enabled,
    verifier: source.verifier,
    tolerance: stripe ? textOf(options.toleranceSeconds) : "",
    hmacHeader: hmac ? textOf(options.header) : "",
    hmacAlgorithm: hmac ? textOf(options.algorithm, HMAC_ALGORITHMS[0]) : HMAC_ALGORITHMS[0],
    hmacEncoding: hmac ? textOf(options.encoding, HMAC_ENCODINGS[0]) : HMAC_ENCODINGS[0],
    hmacPrefix: hmac ? textOf(options.prefix) : "",
    secret: "",
    dedupeMode: source.dedupeMode,
    dedupeHeader: source.dedupeHeader ?? "",
  }
}

/**
 * A number as the API takes one: `5`, not `"5"`. What was typed and is no whole number goes as
 * it is, so that the API says what is wrong with it.
 */
const numberOr = (typed: string): number | string =>
  /^-?\d{1,15}$/.test(typed.trim()) ? Number(typed.trim()) : typed

/**
 * The options of the verifier that the form has chosen, from the fields of that verifier. A
 * field with nothing in it is left out, so that the API uses its own value or asks for one.
 *
 * @return `undefined` for a verifier that the form has no fields for
 */
export function optionsOf(form: SourceForm): Options | undefined {
  switch (form.verifier) {
    case "none":
    case "github":
      return {}
    case "stripe":
      return form.tolerance === "" ? {} : { toleranceSeconds: numberOr(form.tolerance) }
    case "hmac":
      return {
        ...(form.hmacHeader === "" ? {} : { header: form.hmacHeader }),
        algorithm: form.hmacAlgorithm,
        encoding: form.hmacEncoding,
        ...(form.hmacPrefix === "" ? {} : { prefix: form.hmacPrefix }),
      }
    default:
      return undefined
  }
}

/** The dedupe header of the form, which a source has with the dedupe mode `header` only. */
const headerOf = (form: SourceForm) =>
  form.dedupeMode === "header" && form.dedupeHeader !== ""
    ? { dedupeHeader: form.dedupeHeader }
    : {}

/** What creates the source of a form. */
export function newSource(form: SourceForm): NewSource {
  return {
    name: form.name,
    ...(form.slug === "" ? {} : { slug: form.slug }),
    enabled: form.enabled,
    verifier: form.verifier,
    verifierConfig: optionsOf(form) ?? {},
    // A secret that was typed before the verifier became one that checks nothing is not sent.
    ...(form.secret !== "" && checksSignature(form.verifier) ? { secret: form.secret } : {}),
    dedupeMode: form.dedupeMode,
    ...headerOf(form),
  }
}

const same = (one: unknown, other: unknown) => JSON.stringify(one) === JSON.stringify(other)

/**
 * What changes a source into what its form says: the fields that are not what they were when
 * the form was opened, and no others. What somebody else changed meanwhile then stays, unless
 * the form changed the same field.
 *
 * @param before the source as it was when the form was opened
 * @return the change, which names no field if the form changed nothing
 */
export function sourceChange(form: SourceForm, before: Source): SourceChange {
  const was = formOf(before)
  const change: SourceChange = {}
  if (form.name !== was.name) {
    change.name = form.name
  }
  if (form.slug !== was.slug) {
    change.slug = form.slug
  }
  if (form.enabled !== was.enabled) {
    change.enabled = form.enabled
  }
  const another = form.verifier !== was.verifier
  if (another) {
    change.verifier = form.verifier
  }
  // The options are replaced as a whole. With another verifier they are named even if there
  // are none: the API starts another verifier without options anyway.
  const options = optionsOf(form)
  if (options !== undefined && (another || !same(options, optionsOf(was)))) {
    change.verifierConfig = options
  }
  if (form.secret !== "" && checksSignature(form.verifier)) {
    change.secret = form.secret
  }
  if (form.dedupeMode !== was.dedupeMode) {
    change.dedupeMode = form.dedupeMode
  }
  // A source has the header with the mode `header` only: the API takes it away with another
  // mode. So a change to that mode finds none, and names the one of the form.
  const header = headerOf(form).dedupeHeader
  if (header !== undefined && header !== was.dedupeHeader) {
    change.dedupeHeader = header
  }
  return change
}

/** Whether a change names no field: the form is what the source is. */
export function changesNothing(change: SourceChange): boolean {
  return Object.keys(change).length === 0
}
