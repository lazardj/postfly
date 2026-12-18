import { describe, expect, test } from "vitest"

import { connectionTitle, filterSummary } from "./title"

const SOURCE = "0193a6b2-7c1e-7000-8000-000000000001"
const DESTINATION = "0193a6b2-7c1e-7000-8000-000000000002"

describe("what a connection is called", () => {
  test("is its name, whatever its ends are called", () => {
    const connection = { name: "Paid invoices", sourceId: SOURCE, destinationId: DESTINATION }

    expect(connectionTitle(connection, { source: "Shop", destination: "Billing" })).toBe(
      "Paid invoices"
    )
  })

  test("is where it goes from and to, when it has no name", () => {
    const connection = { name: null, sourceId: SOURCE, destinationId: DESTINATION }

    expect(connectionTitle(connection, { source: "Shop", destination: "Billing" })).toBe(
      "Shop → Billing"
    )
  })

  test("calls an end by its short id until its name is known", () => {
    const connection = { name: null, sourceId: SOURCE, destinationId: DESTINATION }

    const called = connectionTitle(connection, { destination: "Billing" })

    expect(called).toBe("0193a6b2…0001 → Billing")
    expect(connectionTitle(connection, {})).toBe("0193a6b2…0001 → 0193a6b2…0002")
  })
})

describe("which events a connection passes on", () => {
  test.each([
    [0, "All events"],
    [1, "1 rule"],
    [2, "2 rules"],
    [100, "100 rules"],
  ])("with %d rules: %s", (rules, summary) => {
    expect(filterSummary(rules)).toBe(summary)
  })
})
