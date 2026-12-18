import type { components } from "../api/schema"
import { numberOr } from "../typed"

type Destination = components["schemas"]["DestinationView"]
type NewDestination = components["schemas"]["NewDestination"]
type DestinationChange = components["schemas"]["DestinationChange"]

/** How long an attempt may take at a new destination, in milliseconds, unless it says. */
export const TIMEOUT_MS = 10_000

/** How many deliveries may be under way to a new destination at once, unless it says. */
export const MAX_CONCURRENCY = 5

/** A header that the form adds, as it was typed. Its `key` tells the rows apart. */
export interface AddedHeader {
  key: number
  name: string
  value: string
}

/**
 * A header that the destination has. Its value is never on the screen: no answer of the API
 * has it, so a header is given a new value or taken away, and never edited.
 */
export interface KnownHeader {
  name: string
  /** A new value. Nothing means: the one that it has. */
  value: string
  removed: boolean
}

/** What the form of a destination has in its fields, as it was typed. */
export interface DestinationForm {
  name: string
  url: string
  /** The `timeoutMs`. Nothing means, for a new destination: what Postfly gives it. */
  timeout: string
  /** The `maxConcurrency`. Nothing means, for a new destination: what Postfly gives it. */
  concurrency: string
  /** A new signing secret. Nothing means: none for a new destination, the one it has otherwise. */
  signingSecret: string
  /** Whether the signing secret that the destination has is taken away. */
  unsigned: boolean
  known: KnownHeader[]
  added: AddedHeader[]
  /** Whether every header is taken away: the one change of headers that cannot be read. */
  noHeaders: boolean
  /** Whether a new destination starts paused. A destination that there is has buttons for it. */
  paused: boolean
}

/**
 * The fields of a destination that a request can name, and that the API names when it refuses
 * one. The form has a place for what the API says about each.
 */
export const DESTINATION_FIELDS = [
  "name",
  "url",
  "headers",
  "signingSecret",
  "timeoutMs",
  "maxConcurrency",
  "paused",
] as const satisfies readonly (keyof NewDestination)[]

export type DestinationField = (typeof DESTINATION_FIELDS)[number]

/**
 * Whether the form has a field on the screen for what the API says about `field`. Only the
 * form of a new destination has the pause: a destination that there is has buttons for it.
 */
export function hasPlace(field: string | undefined, isNew: boolean): field is DestinationField {
  return (
    (DESTINATION_FIELDS as readonly (string | undefined)[]).includes(field) &&
    (isNew || field !== "paused")
  )
}

/** The form of a destination that does not exist yet. */
export const NEW_DESTINATION: DestinationForm = {
  name: "",
  url: "",
  timeout: "",
  concurrency: "",
  signingSecret: "",
  unsigned: false,
  known: [],
  added: [],
  noHeaders: false,
  paused: false,
}

/** The form of a destination as the API has it. No secret and no value of a header is there. */
export function formOf(destination: Destination): DestinationForm {
  return {
    name: destination.name,
    url: destination.url,
    timeout: String(destination.timeoutMs),
    concurrency: String(destination.maxConcurrency),
    signingSecret: "",
    unsigned: false,
    known: (destination.headerNames ?? []).map((name) => ({ name, value: "", removed: false })),
    added: [],
    noHeaders: false,
    paused: destination.paused,
  }
}

/** The form with one more header to add, with nothing in it yet. */
export function addHeader(form: DestinationForm, key: number): DestinationForm {
  return { ...form, added: [...form.added, { key, name: "", value: "" }] }
}

/** The form with something else typed into a header that it adds. */
export function changeAdded(
  form: DestinationForm,
  key: number,
  change: Partial<Pick<AddedHeader, "name" | "value">>
): DestinationForm {
  return {
    ...form,
    added: form.added.map((header) => (header.key === key ? { ...header, ...change } : header)),
  }
}

/** The form without a header that it would have added. */
export function dropAdded(form: DestinationForm, key: number): DestinationForm {
  return { ...form, added: form.added.filter((header) => header.key !== key) }
}

/** The form with a new value for a header that the destination has, or with it taken away. */
export function changeKnown(
  form: DestinationForm,
  name: string,
  change: Partial<Pick<KnownHeader, "value" | "removed">>
): DestinationForm {
  return {
    ...form,
    known: form.known.map((header) => (header.name === name ? { ...header, ...change } : header)),
  }
}

/**
 * The headers that the form changes, in their order: a text sets one, `null` takes it away. A
 * row with nothing in it changes nothing.
 */
function headerChanges(form: DestinationForm): [string, string | null][] {
  return [
    ...form.known
      .filter((header) => header.removed || header.value !== "")
      .map((header): [string, string | null] => [
        header.name,
        header.removed ? null : header.value,
      ]),
    ...form.added
      .filter((header) => header.name !== "" || header.value !== "")
      .map((header): [string, string] => [header.name, header.value]),
  ]
}

/**
 * A name that the form gives two headers, as it was typed. A request cannot name it twice: a
 * JSON object keeps one of them, without a word. The API sees, and refuses, the same name in
 * another case, so the form does not look for that.
 */
export function namedTwice(form: DestinationForm): string | undefined {
  const seen = new Set<string>()
  for (const [name] of headerChanges(form)) {
    if (seen.has(name)) {
      return name
    }
    seen.add(name)
  }
  return undefined
}

/** What the form says about a name that it gives two headers (`namedTwice`). */
export function twiceMessage(name: string): string {
  return name === ""
    ? "Two of the headers have no name. Give each header a name of its own."
    : `Two of the headers are named ${name}. Give each header a name of its own.`
}

/**
 * The change of the headers, which names the headers that it changes and leaves the others:
 * nobody can send the values of the others along, because nothing shows them.
 *
 * @return the change, `null` to take every header away, or `undefined` for no change
 */
export function headersOf(form: DestinationForm): Record<string, string | null> | null | undefined {
  if (form.noHeaders) {
    return null
  }
  const changes = headerChanges(form)
  return changes.length === 0 ? undefined : Object.fromEntries(changes)
}

/**
 * A number as the API takes one. The type of the client takes a number and nothing else, and
 * a text that is no whole number goes to the API all the same, so that the API says what is
 * wrong with it (`numberOr`).
 */
const typedNumber = (typed: string) => numberOr(typed) as number

/** What creates the destination of a form. */
export function newDestination(form: DestinationForm): NewDestination {
  const headers = headersOf(form)
  return {
    name: form.name,
    url: form.url,
    ...(headers ? { headers } : {}),
    ...(form.signingSecret === "" ? {} : { signingSecret: form.signingSecret }),
    ...(form.timeout === "" ? {} : { timeoutMs: typedNumber(form.timeout) }),
    ...(form.concurrency === "" ? {} : { maxConcurrency: typedNumber(form.concurrency) }),
    paused: form.paused,
  }
}

/**
 * What changes a destination into what its form says: the fields that are not what they were
 * when the form was opened, and no others. Whether it is paused is not among them.
 *
 * @param before the destination as it was when the form was opened
 */
export function destinationChange(form: DestinationForm, before: Destination): DestinationChange {
  const was = formOf(before)
  const change: DestinationChange = {}
  if (form.name !== was.name) {
    change.name = form.name
  }
  if (form.url !== was.url) {
    change.url = form.url
  }
  if (form.timeout !== was.timeout) {
    change.timeoutMs = typedNumber(form.timeout)
  }
  if (form.concurrency !== was.concurrency) {
    change.maxConcurrency = typedNumber(form.concurrency)
  }
  if (form.signingSecret !== "") {
    change.signingSecret = form.signingSecret
  } else if (form.unsigned && before.signingSecretSet) {
    change.signingSecret = null
  }
  const headers = headersOf(form)
  if (headers !== undefined) {
    change.headers = headers
  }
  return change
}

/** Whether a change names no field: the form is what the destination is. */
export function changesNothing(change: DestinationChange): boolean {
  return Object.keys(change).length === 0
}
