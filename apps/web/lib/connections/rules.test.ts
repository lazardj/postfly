import { readFileSync } from "node:fs"

import { describe, expect, test } from "vitest"

import document from "../api/openapi.json"
import {
  changeRow,
  CONDITION_NAMES,
  CONDITIONS,
  fieldsOf,
  type FilterRule,
  hasTypedValue,
  kindsOf,
  NEW_RULE,
  OPERATORS,
  problemOf,
  type RuleFields,
  type RuleRow,
  ruleOf,
  rowsOf,
  rulesOf,
  rulesProblem,
  TARGETS,
} from "./rules"

const GUIDE = new URL("../../../../docs/filters.md", import.meta.url)

/** A row that was typed: it came from nowhere. */
const typed = (fields: Partial<RuleFields>, key = 1): RuleRow => ({
  key,
  fields: { ...NEW_RULE, ...fields },
})

/** The rules of the JSON examples of the guide to the filters. */
function examplesOfTheGuide(): FilterRule[] {
  const guide = readFileSync(GUIDE, "utf8")
  return [...guide.matchAll(/```json\n([\s\S]*?)```/g)].flatMap(
    (match) => JSON.parse(match[1] ?? "[]") as FilterRule[]
  )
}

describe("the operators", () => {
  test("are those of the API, in its order", () => {
    expect([...OPERATORS]).toEqual(document.components.schemas.FilterRule.properties.op.enum)
  })

  test("are each a condition, and exists is two: there is a value, and there is none", () => {
    expect(CONDITIONS.filter((condition) => condition !== "missing")).toEqual([...OPERATORS])
    expect(Object.keys(CONDITION_NAMES)).toEqual([...CONDITIONS])
    expect(new Set(Object.values(CONDITION_NAMES)).size).toBe(CONDITIONS.length)
  })
})

describe("the kinds of value of a rule", () => {
  test("are text for a header, which is always text", () => {
    for (const condition of ["eq", "neq", "contains", "in"] as const) {
      expect(kindsOf("header", condition)).toEqual(["text"])
    }
  })

  test("are any value but a list or an object for the body, and text or numbers for in", () => {
    for (const condition of ["eq", "neq", "contains"] as const) {
      expect(kindsOf("path", condition)).toEqual(["text", "number", "true", "false", "null"])
    }
    expect(kindsOf("path", "in")).toEqual(["text", "number"])
  })

  test("are a number for the comparisons, and none for whether there is a value", () => {
    for (const target of TARGETS) {
      for (const condition of ["gt", "gte", "lt", "lte"] as const) {
        expect(kindsOf(target, condition)).toEqual(["number"])
      }
      expect(kindsOf(target, "exists")).toEqual([])
      expect(kindsOf(target, "missing")).toEqual([])
    }
  })

  test("have something to type for text and numbers only", () => {
    expect(hasTypedValue("eq", "text")).toBe(true)
    expect(hasTypedValue("in", "number")).toBe(true)
    expect(hasTypedValue("eq", "true")).toBe(false)
    expect(hasTypedValue("eq", "null")).toBe(false)
    expect(hasTypedValue("exists", "text")).toBe(false)
    expect(hasTypedValue("missing", "text")).toBe(false)
  })
})

describe("a rule of the API", () => {
  test.each(examplesOfTheGuide())("is shown by the fields, and made again the same: %j", (rule) => {
    const fields = fieldsOf(rule)

    expect(fields).not.toBeNull()
    expect(ruleOf({ key: 1, fields })).toEqual(rule)
  })

  test.each<[FilterRule, RuleFields]>([
    [
      { path: "$.type", op: "eq", value: "invoice.paid" },
      { target: "path", where: "$.type", condition: "eq", kind: "text", value: "invoice.paid" },
    ],
    [
      { path: "$.amount", op: "gte", value: 1000 },
      { target: "path", where: "$.amount", condition: "gte", kind: "number", value: "1000" },
    ],
    [
      { path: "$.paid", op: "neq", value: true },
      { target: "path", where: "$.paid", condition: "neq", kind: "true", value: "" },
    ],
    [
      { path: "$.note", op: "eq", value: null },
      { target: "path", where: "$.note", condition: "eq", kind: "null", value: "" },
    ],
    [
      { header: "X-GitHub-Event", op: "in", value: ["push", "release"] },
      {
        target: "header",
        where: "X-GitHub-Event",
        condition: "in",
        kind: "text",
        value: "push\nrelease",
      },
    ],
    [
      { path: "$.code", op: "in", value: [200, 201.5] },
      { target: "path", where: "$.code", condition: "in", kind: "number", value: "200\n201.5" },
    ],
    [
      { path: "$.id", op: "exists" },
      { target: "path", where: "$.id", condition: "exists", kind: "text", value: "" },
    ],
    [
      { path: "$.id", op: "exists", value: true },
      { target: "path", where: "$.id", condition: "exists", kind: "text", value: "" },
    ],
    [
      { header: "X-Test", op: "exists", value: false },
      { target: "header", where: "X-Test", condition: "missing", kind: "text", value: "" },
    ],
  ])("is in the fields as it is: %j", (rule, fields) => {
    expect(fieldsOf(rule)).toEqual(fields)
  })

  test.each<FilterRule>([
    { path: "$.tags", op: "in", value: ["a", 1] },
    { path: "$.flags", op: "in", value: [true, false] },
    { path: "$.flags", op: "in", value: [true] },
    { path: "$.notes", op: "in", value: [null] },
    { header: "X-Code", op: "in", value: [200, 201] },
    { path: "$.tags", op: "in", value: ["a", ""] },
    { path: "$.tags", op: "in", value: ["two\nlines"] },
    { path: "$.tags", op: "in", value: [] },
    { path: "$.note", op: "eq", value: "two\nlines" },
    { path: "$.items", op: "eq", value: [1] },
    { path: "$.items", op: "eq", value: { a: 1 } },
    { header: "X-Count", op: "eq", value: 5 },
    { path: "$.id", op: "exists", value: "yes" },
    { path: "$.a", header: "X-A", op: "eq", value: "a" },
    { op: "eq", value: "a" },
    // An operator that the web app does not know yet, and a condition that is no operator.
    { path: "$.a", op: "matches", value: "a" } as unknown as FilterRule,
    { path: "$.a", op: "missing" } as unknown as FilterRule,
  ])("that the fields cannot show is kept as it is: %j", (rule) => {
    const [row] = rowsOf([rule])

    expect(row?.fields).toBeNull()
    expect(ruleOf(row as RuleRow)).toBe(rule)
    // There is nothing to change in it.
    expect(changeRow(row as RuleRow, { where: "$.other" })).toBe(row)
  })

  test("is sent as it came while its row is as it came", () => {
    const rule: FilterRule = { path: "$.amount", op: "gte", value: 1e3 }
    const [row] = rowsOf([rule])

    expect(ruleOf(row as RuleRow)).toBe(rule)
  })

  test("is made from its fields once its row was changed", () => {
    const [row] = rowsOf([{ path: "$.id", op: "exists" }])

    const changed = changeRow(row as RuleRow, { where: "$.customer.id" })

    expect(changed.came).toBeUndefined()
    expect(ruleOf(changed)).toEqual({ path: "$.customer.id", op: "exists" })
  })
})

describe("the rows of the rules", () => {
  test("have keys below 0, in their order, so that the rows that are added have their own", () => {
    const rows = rowsOf([
      { path: "$.a", op: "exists" },
      { path: "$.b", op: "exists" },
    ])

    expect(rows.map((row) => row.key)).toEqual([-1, -2])
  })

  test("keep their key when they change", () => {
    expect(changeRow(typed({}, 7), { where: "$.x" }).key).toBe(7)
  })

  test("give a header a text, whatever kind its value had for the body", () => {
    const row = typed({ condition: "eq", kind: "null" })

    expect(changeRow(row, { target: "header" }).fields?.kind).toBe("text")
  })

  test("give in a text for a kind that a list does not take", () => {
    expect(changeRow(typed({ kind: "true" }), { condition: "in" }).fields?.kind).toBe("text")
    expect(changeRow(typed({ kind: "number" }), { condition: "in" }).fields?.kind).toBe("number")
  })

  test("give a comparison a number", () => {
    expect(changeRow(typed({ kind: "text" }), { condition: "gte" }).fields?.kind).toBe("number")
  })

  test("keep the value that was typed when the condition changes", () => {
    const row = changeRow(typed({ value: "invoice.paid" }), { condition: "neq" })

    expect(row.fields?.value).toBe("invoice.paid")
  })
})

describe("a rule that was typed", () => {
  test.each<[Partial<RuleFields>, FilterRule]>([
    [
      { where: "$.type", value: "invoice.paid" },
      { path: "$.type", op: "eq", value: "invoice.paid" },
    ],
    [
      { where: "$.type", value: "" },
      { path: "$.type", op: "eq", value: "" },
    ],
    [
      { where: "$.n", kind: "number", value: "1000" },
      { path: "$.n", op: "eq", value: 1000 },
    ],
    [
      { where: "$.n", kind: "number", value: "1e3" },
      { path: "$.n", op: "eq", value: 1000 },
    ],
    [
      { where: "$.ok", kind: "true", value: "ignored" },
      { path: "$.ok", op: "eq", value: true },
    ],
    [
      { where: "$.ok", kind: "false" },
      { path: "$.ok", op: "eq", value: false },
    ],
    [
      { where: "$.note", kind: "null" },
      { path: "$.note", op: "eq", value: null },
    ],
    [
      { target: "header", where: "X-GitHub-Event", condition: "neq", value: "ping" },
      { header: "X-GitHub-Event", op: "neq", value: "ping" },
    ],
    [
      { where: "$.tags", condition: "contains", value: "wholesale" },
      { path: "$.tags", op: "contains", value: "wholesale" },
    ],
    [
      { target: "header", where: "X-E", condition: "in", value: "push\n\nrelease\n" },
      { header: "X-E", op: "in", value: ["push", "release"] },
    ],
    [
      { where: "$.code", condition: "in", kind: "number", value: "200\n201" },
      { path: "$.code", op: "in", value: [200, 201] },
    ],
    [
      { where: "$.amount", condition: "gte", kind: "number", value: " 10.5 " },
      { path: "$.amount", op: "gte", value: 10.5 },
    ],
    [
      { where: "$.id", condition: "exists", value: "ignored" },
      { path: "$.id", op: "exists" },
    ],
    [
      { target: "header", where: "X-Test", condition: "missing" },
      { header: "X-Test", op: "exists", value: false },
    ],
  ])("is sent as it was typed: %j", (fields, rule) => {
    expect(ruleOf(typed(fields))).toEqual(rule)
  })

  test("is sent with what is no number as it was typed, for a comparison: the API says so", () => {
    const row = typed({ where: "$.amount", condition: "gt", kind: "number", value: "much" })

    expect(ruleOf(row)).toEqual({ path: "$.amount", op: "gt", value: "much" })
    expect(problemOf(row, 1)).toBeUndefined()
  })

  test("says when a value that is to be a number is none: the API would take it as text", () => {
    expect(problemOf(typed({ kind: "number", value: "1,000" }), 3)).toBe(
      'Rule 3: "1,000" is not a number.'
    )
    expect(problemOf(typed({ condition: "in", kind: "number", value: "200\nok\n201" }), 1)).toBe(
      'Rule 1: "ok" is not a number.'
    )
    expect(problemOf(typed({ kind: "number", value: "" }), 2)).toBe('Rule 2: "" is not a number.')
  })

  test("has no problem with text, with a number, or without a value", () => {
    expect(problemOf(typed({ kind: "text", value: "1,000" }), 1)).toBeUndefined()
    expect(problemOf(typed({ kind: "number", value: "-2.5" }), 1)).toBeUndefined()
    expect(problemOf(typed({ condition: "exists", kind: "number", value: "x" }), 1)).toBeUndefined()
    expect(problemOf(typed({ kind: "null", value: "x" }), 1)).toBeUndefined()
  })
})

describe("the rules of a connection", () => {
  test("are those of the rows, in their order", () => {
    const came: FilterRule = { header: "X-A", op: "exists" }
    const rows = [...rowsOf([came]), typed({ where: "$.b", value: "b" }, 1)]

    expect(rulesOf(rows)).toEqual([came, { path: "$.b", op: "eq", value: "b" }])
  })

  test("say the first problem that the API cannot see, with the number of its rule", () => {
    const rows = [
      typed({ value: "fine" }, 1),
      typed({ kind: "number", value: "one" }, 2),
      typed({ kind: "number", value: "two" }, 3),
    ]

    expect(rulesProblem(rows)).toBe('Rule 2: "one" is not a number.')
    expect(rulesProblem(rows.slice(0, 1))).toBeUndefined()
    expect(rulesProblem([])).toBeUndefined()
  })
})
