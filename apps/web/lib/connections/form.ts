import type { components } from "../api/schema"
import { decimalOr, numberOr } from "../typed"
import { changeRow, NEW_RULE, type RuleFields, type RuleRow, rowsOf, rulesOf } from "./rules"

type Connection = components["schemas"]["ConnectionView"]
type NewConnection = components["schemas"]["NewConnection"]
type ConnectionChange = components["schemas"]["ConnectionChange"]
type RetryPolicy = components["schemas"]["RetryPolicy"]
type NewRetryPolicy = components["schemas"]["NewRetryPolicy"]

/** The retry policy of a connection that does not set its own, as the backend has it. */
export const DEFAULT_RETRY_POLICY: RetryPolicy = {
  maxAttempts: 8,
  schedule: ["10s", "30s", "2m", "10m", "1h", "6h", "12h"],
  jitter: 0.2,
  retryOn4xx: false,
}

/** What the form of a connection has in its fields, as it was typed. */
export interface ConnectionForm {
  /** The source, for a new connection. One that there is keeps its own. */
  sourceId: string
  /** The destination, for a new connection. One that there is keeps its own. */
  destinationId: string
  name: string
  rules: RuleRow[]
  /** The `maxAttempts` of the retry policy. Nothing means: what Postfly gives it. */
  maxAttempts: string
  /** The waits of the schedule, apart by commas or spaces. Nothing means: Postfly's. */
  schedule: string
  /** The `jitter` of the retry policy. Nothing means: what Postfly gives it. */
  jitter: string
  retryOn4xx: boolean
  enabled: boolean
}

/**
 * The fields of a connection that a request can name, and that the API names when it refuses
 * one. The form has a place for what the API says about each.
 */
export const CONNECTION_FIELDS = [
  "sourceId",
  "destinationId",
  "name",
  "filterRules",
  "retryPolicy",
  "enabled",
] as const satisfies readonly (keyof NewConnection)[]

export type ConnectionField = (typeof CONNECTION_FIELDS)[number]

/**
 * Whether the form has a field on the screen for what the API says about `field`. Only the form
 * of a new connection has its source and its destination: a connection keeps them.
 */
export function hasPlace(field: string | undefined, isNew: boolean): field is ConnectionField {
  return (
    (CONNECTION_FIELDS as readonly (string | undefined)[]).includes(field) &&
    (isNew || (field !== "sourceId" && field !== "destinationId"))
  )
}

/** How the form writes the waits of a schedule. */
export const scheduleText = (waits: readonly string[]) => waits.join(", ")

/** The fields of a retry policy, as the form shows them. */
function policyFields(policy: RetryPolicy) {
  return {
    maxAttempts: String(policy.maxAttempts),
    schedule: scheduleText(policy.schedule),
    jitter: String(policy.jitter),
    retryOn4xx: policy.retryOn4xx,
  }
}

/**
 * The form of a connection that does not exist yet. It shows the retry policy that Postfly
 * gives a connection, to be changed where it does not fit.
 *
 * @param sourceId the source that it starts with, such as the one of a link from its page
 * @param destinationId the destination that it starts with
 */
export function newConnectionForm(sourceId = "", destinationId = ""): ConnectionForm {
  return {
    sourceId,
    destinationId,
    name: "",
    rules: [],
    ...policyFields(DEFAULT_RETRY_POLICY),
    enabled: true,
  }
}

/** The form with one more rule, which looks for a text at a path. */
export function addRule(form: ConnectionForm, key: number): ConnectionForm {
  return { ...form, rules: [...form.rules, { key, fields: NEW_RULE }] }
}

/** The form with something else typed into one of its rules. */
export function changeRule(
  form: ConnectionForm,
  key: number,
  change: Partial<RuleFields>
): ConnectionForm {
  return {
    ...form,
    rules: form.rules.map((row) => (row.key === key ? changeRow(row, change) : row)),
  }
}

/** The form without one of its rules. */
export function dropRule(form: ConnectionForm, key: number): ConnectionForm {
  return { ...form, rules: form.rules.filter((row) => row.key !== key) }
}

/** The form of a connection as the API has it. */
export function formOf(connection: Connection): ConnectionForm {
  return {
    sourceId: connection.sourceId,
    destinationId: connection.destinationId,
    name: connection.name ?? "",
    rules: rowsOf(connection.filterRules),
    ...policyFields(connection.retryPolicy),
    enabled: connection.enabled,
  }
}

/** The waits of a schedule as they were typed, apart by commas, spaces or both. */
export const waitsOf = (typed: string) => typed.split(/[\s,]+/).filter((wait) => wait !== "")

/**
 * The retry policy that the form says. A field that is empty is left out, and gets what Postfly
 * gives it. The types of the client take numbers, and a text that is no number goes to the API
 * all the same, so that the API says what is wrong with it.
 */
export function retryPolicyOf(form: ConnectionForm): NewRetryPolicy {
  const waits = waitsOf(form.schedule)
  return {
    ...(form.maxAttempts.trim() === ""
      ? {}
      : { maxAttempts: numberOr(form.maxAttempts) as number }),
    ...(waits.length === 0 ? {} : { schedule: waits }),
    ...(form.jitter.trim() === "" ? {} : { jitter: decimalOr(form.jitter) as number }),
    retryOn4xx: form.retryOn4xx,
  }
}

/** What creates the connection of a form. */
export function newConnection(form: ConnectionForm): NewConnection {
  return {
    sourceId: form.sourceId,
    destinationId: form.destinationId,
    ...(form.name === "" ? {} : { name: form.name }),
    ...(form.rules.length === 0 ? {} : { filterRules: rulesOf(form.rules) }),
    retryPolicy: retryPolicyOf(form),
    enabled: form.enabled,
  }
}

/**
 * Whether two JSON values are the same, whatever the order of the names of their objects. The
 * API gives the names of a rule in an order of its own: PostgreSQL keeps JSON so.
 */
export function sameJson(a: unknown, b: unknown): boolean {
  const ordered = (_: string, value: unknown) =>
    value !== null && typeof value === "object" && !Array.isArray(value)
      ? Object.fromEntries(
          Object.entries(value).sort(([one], [other]) => (one < other ? -1 : one > other ? 1 : 0))
        )
      : value
  return JSON.stringify(a, ordered) === JSON.stringify(b, ordered)
}

/**
 * What changes a connection into what its form says: the fields that are not what they were
 * when the form was opened, and no others. The rules and the retry policy are each replaced as
 * a whole, so either is sent whole when anything in it changed. A name that is taken away is
 * `null`.
 *
 * @param before the connection as it was when the form was opened
 */
export function connectionChange(form: ConnectionForm, before: Connection): ConnectionChange {
  const was = formOf(before)
  const change: ConnectionChange = {}
  if (form.name !== was.name) {
    change.name = form.name === "" ? null : form.name
  }
  const rules = rulesOf(form.rules)
  if (!sameJson(rules, before.filterRules)) {
    change.filterRules = rules
  }
  const policy = retryPolicyOf(form)
  if (!sameJson(policy, retryPolicyOf(was))) {
    change.retryPolicy = policy
  }
  if (form.enabled !== was.enabled) {
    change.enabled = form.enabled
  }
  return change
}

/** Whether a change names no field: the form is what the connection is. */
export function changesNothing(change: ConnectionChange): boolean {
  return Object.keys(change).length === 0
}
