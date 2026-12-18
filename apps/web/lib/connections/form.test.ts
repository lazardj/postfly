import { readFileSync } from "node:fs"

import { describe, expect, test } from "vitest"

import document from "../api/openapi.json"
import type { components } from "../api/schema"
import {
  addRule,
  changeRule,
  changesNothing,
  CONNECTION_FIELDS,
  connectionChange,
  type ConnectionForm,
  DEFAULT_RETRY_POLICY,
  dropRule,
  formOf,
  hasPlace,
  newConnection,
  newConnectionForm,
  retryPolicyOf,
  sameJson,
  waitsOf,
} from "./form"
import { NEW_RULE } from "./rules"

type Connection = components["schemas"]["ConnectionView"]

const RETRY_POLICY = new URL(
  "../../../../backend/src/main/java/org/postfly/connections/RetryPolicy.java",
  import.meta.url
)

const SOURCE = "0193a6b2-7c1e-7000-8000-000000000001"
const DESTINATION = "0193a6b2-7c1e-7000-8000-000000000002"

const connection = (more: Partial<Connection> = {}): Connection => ({
  id: "0193a6b2-7c1e-7000-8000-1a2b3c4d5e6f",
  sourceId: SOURCE,
  destinationId: DESTINATION,
  name: "Paid invoices",
  filterRules: [{ path: "$.type", op: "eq", value: "invoice.paid" }],
  retryPolicy: DEFAULT_RETRY_POLICY,
  enabled: true,
  createdAt: "2026-12-18T10:00:00Z",
  updatedAt: "2026-12-18T10:00:00Z",
  ...more,
})

const typed = (more: Partial<ConnectionForm>): ConnectionForm => ({
  ...newConnectionForm(SOURCE, DESTINATION),
  ...more,
})

/** A wait of the backend's default schedule, as the API writes it. */
function waitOf(java: string): string {
  const [, unit, amount] = /Duration\.of(Seconds|Minutes|Hours|Days)\((\d+)\)/.exec(java) ?? []
  const letter = { Seconds: "s", Minutes: "m", Hours: "h", Days: "d" }[unit ?? ""]
  if (letter === undefined) {
    throw new Error(`No wait in ${java}`)
  }
  return `${amount}${letter}`
}

describe("the default retry policy", () => {
  test("is the one of the backend", () => {
    const java = readFileSync(RETRY_POLICY, "utf8")
    const [, body] = /RetryPolicy DEFAULT =\s*new RetryPolicy\(([\s\S]*?)\);/.exec(java) ?? []
    const [, maxAttempts, waits, jitter, retryOn4xx] =
      /^\s*(\d+),\s*List\.of\(([\s\S]*?)\),\s*([\d.]+),\s*(true|false)\s*$/.exec(body ?? "") ?? []

    expect(DEFAULT_RETRY_POLICY).toEqual({
      maxAttempts: Number(maxAttempts),
      schedule: (waits ?? "").split(",").map(waitOf),
      jitter: Number(jitter),
      retryOn4xx: retryOn4xx === "true",
    })
  })

  test("has the fields of the retry policy of the API", () => {
    const { RetryPolicy } = document.components.schemas

    expect(Object.keys(DEFAULT_RETRY_POLICY).sort()).toEqual(
      Object.keys(RetryPolicy.properties).sort()
    )
  })
})

describe("the fields that the form has a place for", () => {
  test("are those that the API takes for a new connection", () => {
    const { NewConnection } = document.components.schemas

    expect([...CONNECTION_FIELDS].sort()).toEqual(Object.keys(NewConnection.properties).sort())
  })

  test("are those of a change, and the ends, which a change cannot have", () => {
    const { ConnectionChange } = document.components.schemas

    expect(
      CONNECTION_FIELDS.filter((field) => field !== "sourceId" && field !== "destinationId").sort()
    ).toEqual(Object.keys(ConnectionChange.properties).sort())
  })

  test("have the source and the destination only on the form of a new connection", () => {
    for (const field of ["sourceId", "destinationId"]) {
      expect(hasPlace(field, true), field).toBe(true)
      expect(hasPlace(field, false), field).toBe(false)
    }
    for (const field of ["name", "filterRules", "retryPolicy", "enabled"]) {
      expect(hasPlace(field, true), field).toBe(true)
      expect(hasPlace(field, false), field).toBe(true)
    }
  })

  test("are not one that the form does not have, nor none", () => {
    expect(hasPlace("connectionIds", true)).toBe(false)
    expect(hasPlace(undefined, true)).toBe(false)
  })
})

describe("the form of a new connection", () => {
  test("starts with what it was given, enabled, with no rules and Postfly's retries", () => {
    expect(newConnectionForm("a", "b")).toEqual({
      sourceId: "a",
      destinationId: "b",
      name: "",
      rules: [],
      maxAttempts: "8",
      schedule: "10s, 30s, 2m, 10m, 1h, 6h, 12h",
      jitter: "0.2",
      retryOn4xx: false,
      enabled: true,
    })
    expect(newConnectionForm()).toMatchObject({ sourceId: "", destinationId: "" })
  })

  test("is sent with what it says, and with the retry policy that it shows", () => {
    expect(newConnection(typed({}))).toEqual({
      sourceId: SOURCE,
      destinationId: DESTINATION,
      retryPolicy: DEFAULT_RETRY_POLICY,
      enabled: true,
    })
  })

  test("leaves a field of the retry policy that was emptied to Postfly", () => {
    expect(newConnection(typed({ maxAttempts: "", schedule: "", jitter: "" })).retryPolicy).toEqual(
      { retryOn4xx: false }
    )
  })

  test("is sent with its name, its rules and its retries as they were typed", () => {
    const form = addRule(typed({ name: "Paid", maxAttempts: "3", enabled: false }), 1)
    const withRule = changeRule(form, 1, { where: "$.type", value: "invoice.paid" })

    expect(
      newConnection({ ...withRule, schedule: "5s, 1m", jitter: "0", retryOn4xx: true })
    ).toEqual({
      sourceId: SOURCE,
      destinationId: DESTINATION,
      name: "Paid",
      filterRules: [{ path: "$.type", op: "eq", value: "invoice.paid" }],
      retryPolicy: { maxAttempts: 3, schedule: ["5s", "1m"], jitter: 0, retryOn4xx: true },
      enabled: false,
    })
  })

  test("is sent with a name of spaces as it is: the API says what it thinks of it", () => {
    expect(newConnection(typed({ name: "  " })).name).toBe("  ")
  })
})

describe("the rules of the form", () => {
  test("are added at the end, as a path that equals a text", () => {
    const form = addRule(addRule(typed({}), 1), 2)

    expect(form.rules).toEqual([
      { key: 1, fields: NEW_RULE },
      { key: 2, fields: NEW_RULE },
    ])
  })

  test("change one by one", () => {
    const form = changeRule(addRule(addRule(typed({}), 1), 2), 2, { where: "$.b" })

    expect(form.rules.map((row) => row.fields?.where)).toEqual(["", "$.b"])
  })

  test("are taken away one by one", () => {
    const form = dropRule(addRule(addRule(typed({}), 1), 2), 1)

    expect(form.rules.map((row) => row.key)).toEqual([2])
  })
})

describe("the retry policy of the form", () => {
  test("has the waits apart by commas, spaces or both", () => {
    expect(waitsOf("10s, 30s,2m  1h\n6h")).toEqual(["10s", "30s", "2m", "1h", "6h"])
    expect(waitsOf(" , ")).toEqual([])
    expect(waitsOf("")).toEqual([])
  })

  test("sends a number that was typed as a number, and anything else as it was typed", () => {
    const form = typed({ maxAttempts: "3.5", jitter: "a lot", schedule: "soon" })

    expect(retryPolicyOf(form)).toEqual({
      maxAttempts: "3.5",
      schedule: ["soon"],
      jitter: "a lot",
      retryOn4xx: false,
    })
    expect(retryPolicyOf(typed({ maxAttempts: " 12 ", jitter: ".5", schedule: "" }))).toEqual({
      maxAttempts: 12,
      jitter: 0.5,
      retryOn4xx: false,
    })
  })

  test("leaves out what is empty, for Postfly to give it", () => {
    expect(retryPolicyOf(typed({ maxAttempts: " ", jitter: " ", schedule: " " }))).toEqual({
      retryOn4xx: false,
    })
  })
})

describe("the form of a connection that there is", () => {
  test("shows it as it is, its waits apart by commas", () => {
    const rule = { header: "X-GitHub-Event", op: "exists" } as const

    expect(formOf(connection({ name: null, filterRules: [rule], enabled: false }))).toEqual({
      sourceId: SOURCE,
      destinationId: DESTINATION,
      name: "",
      rules: [
        {
          key: -1,
          fields: {
            target: "header",
            where: "X-GitHub-Event",
            condition: "exists",
            kind: "text",
            value: "",
          },
          came: rule,
        },
      ],
      maxAttempts: "8",
      schedule: "10s, 30s, 2m, 10m, 1h, 6h, 12h",
      jitter: "0.2",
      retryOn4xx: false,
      enabled: false,
    })
  })

  test("changes nothing while it is as it was", () => {
    const before = connection()

    expect(connectionChange(formOf(before), before)).toEqual({})
    expect(changesNothing(connectionChange(formOf(before), before))).toBe(true)
  })

  test("changes nothing while a connection without a name is as it was", () => {
    const before = connection({ name: null, filterRules: [] })

    expect(connectionChange(formOf(before), before)).toEqual({})
    expect(connectionChange({ ...formOf(before), name: "Named" }, before)).toEqual({
      name: "Named",
    })
  })

  test("changes nothing for a rule that it cannot show, nor for one that it did not change", () => {
    const before = connection({
      filterRules: [
        { path: "$.tags", op: "in", value: ["a", 1] },
        { path: "$.amount", op: "gte", value: 1e3 },
      ],
    })

    expect(connectionChange(formOf(before), before)).toEqual({})
  })

  test("names what changed, and nothing else", () => {
    const before = connection()

    expect(connectionChange({ ...formOf(before), name: "Paid" }, before)).toEqual({ name: "Paid" })
    expect(connectionChange({ ...formOf(before), enabled: false }, before)).toEqual({
      enabled: false,
    })
  })

  test("takes the name away with null", () => {
    const before = connection()

    expect(connectionChange({ ...formOf(before), name: "" }, before)).toEqual({ name: null })
  })

  test("sends all its rules when one of them changed, the others as they came", () => {
    const kept = { path: "$.tags", op: "in", value: ["a", 1] } as const
    const before = connection({
      filterRules: [{ path: "$.type", op: "eq", value: "invoice.paid" }, kept],
    })
    const form = changeRule(formOf(before), -1, { value: "invoice.failed" })

    expect(connectionChange(form, before)).toEqual({
      filterRules: [{ path: "$.type", op: "eq", value: "invoice.failed" }, kept],
    })
  })

  test("sends all its rules when one is taken away, and none when none is left", () => {
    const before = connection()

    expect(connectionChange(dropRule(formOf(before), -1), before)).toEqual({ filterRules: [] })
  })

  test("changes nothing for a rule that was changed back, whatever the order of its names", () => {
    // As the API gives a rule: PostgreSQL orders the names of a JSON object its own way.
    const before = connection({
      filterRules: [{ op: "eq", path: "$.type", value: "invoice.paid" }],
    })
    const there = changeRule(formOf(before), -1, { value: "invoice.failed" })

    expect(connectionChange(changeRule(there, -1, { value: "invoice.paid" }), before)).toEqual({})
  })

  test("changes nothing for a rule that was changed back to what it was", () => {
    const before = connection()
    const there = changeRule(formOf(before), -1, { value: "invoice.failed" })

    expect(connectionChange(changeRule(there, -1, { value: "invoice.paid" }), before)).toEqual({})
  })

  test("sends the whole retry policy when a part of it changed", () => {
    const before = connection()

    expect(connectionChange({ ...formOf(before), jitter: "0.5" }, before)).toEqual({
      retryPolicy: { ...DEFAULT_RETRY_POLICY, jitter: 0.5 },
    })
    expect(connectionChange({ ...formOf(before), retryOn4xx: true }, before)).toEqual({
      retryPolicy: { ...DEFAULT_RETRY_POLICY, retryOn4xx: true },
    })
  })

  test("sends what is left of the retry policy when a field was emptied: Postfly fills it", () => {
    const before = connection()
    const { schedule, jitter, retryOn4xx } = DEFAULT_RETRY_POLICY

    expect(connectionChange({ ...formOf(before), maxAttempts: "" }, before)).toEqual({
      retryPolicy: { schedule, jitter, retryOn4xx },
    })
  })

  test("changes nothing for waits that are written another way", () => {
    const before = connection()

    expect(
      connectionChange({ ...formOf(before), schedule: "10s 30s 2m 10m 1h 6h 12h" }, before)
    ).toEqual({})
  })

  test("names neither its source nor its destination: a connection keeps them", () => {
    const before = connection()
    const form = { ...formOf(before), sourceId: "other", destinationId: "other" }

    expect(connectionChange(form, before)).toEqual({})
  })
})

describe("two JSON values", () => {
  test("are the same whatever the order of the names of their objects, at any depth", () => {
    expect(
      sameJson({ a: 1, b: { c: [1, { d: 2, e: 3 }] } }, { b: { c: [1, { e: 3, d: 2 }] }, a: 1 })
    ).toBe(true)
    expect(sameJson([{ op: "exists", path: "$.a" }], [{ path: "$.a", op: "exists" }])).toBe(true)
  })

  test("differ by a value, by the order of a list, and by a name that one of them has", () => {
    expect(sameJson({ a: 1 }, { a: 2 })).toBe(false)
    expect(sameJson([1, 2], [2, 1])).toBe(false)
    expect(sameJson({ a: 1 }, { a: 1, b: null })).toBe(false)
    expect(sameJson({ a: "1" }, { a: 1 })).toBe(false)
    expect(sameJson(null, {})).toBe(false)
  })
})
