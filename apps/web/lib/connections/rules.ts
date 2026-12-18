import type { components } from "../api/schema"
import { numberIn } from "../typed"

export type FilterRule = components["schemas"]["FilterRule"]
export type Operator = FilterRule["op"]

/** The operators of a rule, in the order of the guide to the filters. */
export const OPERATORS = [
  "eq",
  "neq",
  "in",
  "contains",
  "exists",
  "gt",
  "gte",
  "lt",
  "lte",
] as const satisfies readonly Operator[]

/** Where a rule looks: in the body, at a path, or at a header. */
export type Target = "path" | "header"

export const TARGETS = ["path", "header"] as const satisfies readonly Target[]

export const TARGET_NAMES: Record<Target, string> = { path: "Body", header: "Header" }

/** What the field of the place of a rule shows while it is empty. */
export const TARGET_EXAMPLES: Record<Target, string> = {
  path: "$.type",
  header: "X-GitHub-Event",
}

/**
 * What a rule asks of the value that it looks at. It is an operator, but for `exists`, which is
 * two conditions: that there is a value, and that there is none.
 */
export type Condition = Exclude<Operator, "exists"> | "exists" | "missing"

export const CONDITIONS = [
  "eq",
  "neq",
  "in",
  "contains",
  "exists",
  "missing",
  "gt",
  "gte",
  "lt",
  "lte",
] as const satisfies readonly Condition[]

export const CONDITION_NAMES: Record<Condition, string> = {
  eq: "equals",
  neq: "does not equal",
  in: "is one of",
  contains: "contains",
  exists: "is there",
  missing: "is not there",
  gt: "is more than",
  gte: "is at least",
  lt: "is less than",
  lte: "is at most",
}

/**
 * What kind of JSON value a rule compares with. The API never takes the number `1000` for the
 * text `"1000"`, so the form does not guess: the kind is chosen.
 */
export type ValueKind = "text" | "number" | "true" | "false" | "null"

export const VALUE_KIND_NAMES: Record<ValueKind, string> = {
  text: "Text",
  number: "Number",
  true: "true",
  false: "false",
  null: "null",
}

const COMPARES_NUMBERS: readonly Condition[] = ["gt", "gte", "lt", "lte"]

/**
 * The kinds of value that a rule can compare with, the first one being what it starts with. A
 * header is always text, and `in` takes a list of texts or of numbers. A rule that needs no
 * value, or a number and nothing else, has no choice.
 */
export function kindsOf(target: Target, condition: Condition): readonly ValueKind[] {
  if (condition === "exists" || condition === "missing") {
    return []
  }
  if (COMPARES_NUMBERS.includes(condition)) {
    return ["number"]
  }
  if (target === "header") {
    return ["text"]
  }
  return condition === "in" ? ["text", "number"] : ["text", "number", "true", "false", "null"]
}

/** Whether a rule with this condition and kind has a value to type. */
export function hasTypedValue(condition: Condition, kind: ValueKind): boolean {
  return condition !== "exists" && condition !== "missing" && (kind === "text" || kind === "number")
}

/** A rule as the form has it in its fields, as it was typed. */
export interface RuleFields {
  target: Target
  /** The path, or the name of the header. */
  where: string
  condition: Condition
  kind: ValueKind
  /** The value, or the values of `in`, one per line. */
  value: string
}

/**
 * A row of the rules of a connection. Its `fields` are what the form shows, or `null` for a rule
 * that the fields cannot show, such as a list of values of more than one kind: that rule is kept
 * as it is, or taken away. A rule that came from the API is in `came` until its row is changed,
 * and is sent as it came: nothing that the admin did not change is written again.
 */
export interface RuleRow {
  key: number
  fields: RuleFields | null
  came?: FilterRule
}

/** The rule of a new row: a path in the body that equals a text. */
export const NEW_RULE: RuleFields = {
  target: "path",
  where: "",
  condition: "eq",
  kind: "text",
  value: "",
}

/** The kind of a value of a rule, or nothing for one that the fields cannot show. */
function kindOf(value: unknown): ValueKind | undefined {
  if (typeof value === "string") {
    // A field of one line cannot hold a line break.
    return value.includes("\n") ? undefined : "text"
  }
  if (typeof value === "number") {
    return "number"
  }
  if (value === true || value === false || value === null) {
    return String(value) as ValueKind
  }
  return undefined
}

/** What a value of a rule is in a field: the kinds `true`, `false` and `null` have none. */
const textOf = (value: unknown, kind: ValueKind) =>
  kind === "text" || kind === "number" ? String(value) : ""

/**
 * The fields of a rule of the API, or `null` if they cannot show it. The fields show a rule that
 * they can make again, the same.
 */
export function fieldsOf(rule: FilterRule): RuleFields | null {
  const hasPath = typeof rule.path === "string"
  const hasHeader = typeof rule.header === "string"
  if (hasPath === hasHeader) {
    return null
  }
  const target: Target = hasPath ? "path" : "header"
  const where = (hasPath ? rule.path : rule.header) ?? ""
  const value: unknown = rule.value
  const blank = { target, where, kind: "text" as ValueKind, value: "" }
  if (rule.op === "exists") {
    if (value === undefined || value === true) {
      return { ...blank, condition: "exists" }
    }
    return value === false ? { ...blank, condition: "missing" } : null
  }
  if (rule.op === "in") {
    if (!Array.isArray(value)) {
      return null
    }
    // An empty list has no kind, and a list of two kinds has two.
    const kinds = new Set(value.map(kindOf))
    const [kind] = kinds
    // One line for each entry, so no entry can be empty: an empty line is no entry.
    if (
      kinds.size !== 1 ||
      kind === undefined ||
      !kindsOf(target, "in").includes(kind) ||
      value.some((entry) => entry === "")
    ) {
      return null
    }
    return { ...blank, condition: "in", kind, value: value.map(String).join("\n") }
  }
  if (!(CONDITIONS as readonly string[]).includes(rule.op)) {
    return null
  }
  const condition = rule.op as Condition
  const kind = kindOf(value)
  if (kind === undefined || !kindsOf(target, condition).includes(kind)) {
    return null
  }
  return { ...blank, condition, kind, value: textOf(value, kind) }
}

/** The rows of the rules of a connection. Their keys are below 0, to leave the others free. */
export function rowsOf(rules: readonly FilterRule[]): RuleRow[] {
  return rules.map((rule, index) => ({ key: -(index + 1), fields: fieldsOf(rule), came: rule }))
}

/**
 * A row with something else in its fields. A kind of value that the rule cannot have any more,
 * such as a number for a header, gives way to the first one that it can have.
 */
export function changeRow(row: RuleRow, change: Partial<RuleFields>): RuleRow {
  if (!row.fields) {
    return row
  }
  const fields = { ...row.fields, ...change }
  const kinds = kindsOf(fields.target, fields.condition)
  const kind = kinds.includes(fields.kind) ? fields.kind : (kinds[0] ?? "text")
  return { key: row.key, fields: { ...fields, kind } }
}

/** The entries of `in`, one per line. A line with nothing on it is no entry. */
const linesOf = (value: string) => value.split("\n").filter((line) => line !== "")

/** The value of a rule, or `undefined` for a rule without one. */
function valueOf(fields: RuleFields): unknown {
  const { condition, kind, value } = fields
  if (condition === "exists") {
    return undefined
  }
  if (condition === "missing") {
    return false
  }
  if (COMPARES_NUMBERS.includes(condition)) {
    // What is no number goes as it was typed, for the API to say so: it refuses text here.
    return numberIn(value) ?? value
  }
  const one = (text: string): unknown =>
    kind === "number" ? (numberIn(text) ?? text) : kind === "text" ? text : JSON.parse(kind)
  return condition === "in" ? linesOf(value).map(one) : one(value)
}

/** The rule of a row, as the API takes it. */
export function ruleOf(row: RuleRow): FilterRule {
  if (row.came || !row.fields) {
    // A row without fields always has the rule that it came with.
    return row.came as FilterRule
  }
  const { target, where, condition } = row.fields
  const value = valueOf(row.fields)
  return {
    ...(target === "path" ? { path: where } : { header: where }),
    op: condition === "missing" ? "exists" : condition,
    ...(value === undefined ? {} : { value }),
  }
}

/**
 * What is wrong with a rule that the API cannot see: a value that was to be a number and is
 * none. The API would take it as text, which is never equal to a number.
 *
 * @param number the number of the rule, from 1, as the API counts them in what it says
 */
export function problemOf(row: RuleRow, number: number): string | undefined {
  const { fields } = row
  if (!fields || fields.kind !== "number" || !hasTypedValue(fields.condition, "number")) {
    return undefined
  }
  if (COMPARES_NUMBERS.includes(fields.condition)) {
    // The API refuses text there, and says so.
    return undefined
  }
  const texts = fields.condition === "in" ? linesOf(fields.value) : [fields.value]
  const wrong = texts.find((text) => numberIn(text) === undefined)
  return wrong === undefined
    ? undefined
    : `Rule ${number}: ${JSON.stringify(wrong)} is not a number.`
}

/** The rules of the rows, in their order. */
export const rulesOf = (rows: readonly RuleRow[]): FilterRule[] => rows.map(ruleOf)

/** What is wrong with the first rule that the API cannot see a problem with, if any is. */
export function rulesProblem(rows: readonly RuleRow[]): string | undefined {
  for (const [index, row] of rows.entries()) {
    const problem = problemOf(row, index + 1)
    if (problem) {
      return problem
    }
  }
  return undefined
}
