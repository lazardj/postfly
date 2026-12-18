import { readFileSync } from "node:fs"

import { describe, expect, test } from "vitest"

import { DELIVERY_STATES, type DeliveryCounts, deliveryNotes, STATE_LABELS } from "./states"

const none: DeliveryCounts = {
  total: 0,
  pending: 0,
  inFlight: 0,
  retrying: 0,
  succeeded: 0,
  failed: 0,
  filtered: 0,
}
const counts = (some: Partial<DeliveryCounts>): DeliveryCounts => {
  const all = { ...none, ...some }
  const total =
    all.pending + all.inFlight + all.retrying + all.succeeded + all.failed + all.filtered
  return { ...all, total }
}
const texts = (some: Partial<DeliveryCounts>) =>
  deliveryNotes(counts(some)).map((note) => note.text)

describe("the states of a delivery", () => {
  const document = JSON.parse(
    readFileSync(new URL("../api/openapi.json", import.meta.url), "utf8")
  ) as { components: { schemas: { DeliveryState: { enum: string[] } } } }
  const ofTheApi = document.components.schemas.DeliveryState.enum

  test("are those of the API, each once", () => {
    expect([...DELIVERY_STATES].sort()).toEqual([...ofTheApi].sort())
  })

  test("start with what asks for a look", () => {
    expect(DELIVERY_STATES.slice(0, 2)).toEqual(["FAILED", "RETRYING"])
    expect(DELIVERY_STATES.at(-1)).toBe("FILTERED")
  })

  test("each have a name of their own", () => {
    const names = ofTheApi.map((state) => STATE_LABELS[state as keyof typeof STATE_LABELS])

    expect(names.every((name) => typeof name === "string" && name.length > 0)).toBe(true)
    expect(new Set(names).size).toBe(ofTheApi.length)
  })

  test("are named as a sentence starts: the name of the state, with spaces", () => {
    for (const state of DELIVERY_STATES) {
      const asWords = state.replaceAll("_", " ").toLowerCase()

      expect(STATE_LABELS[state]).toBe(asWords.charAt(0).toUpperCase() + asWords.slice(1))
    }
  })
})

describe("what the list says about the deliveries of an event", () => {
  test("is nothing for an event that no connection took", () => {
    expect(deliveryNotes(none)).toEqual([])
  })

  test("is that its one delivery succeeded", () => {
    expect(deliveryNotes(counts({ succeeded: 1 }))).toEqual([
      { state: "SUCCEEDED", text: "1/1 succeeded" },
    ])
  })

  test("holds what succeeded against what was to be sent", () => {
    expect(texts({ succeeded: 2, failed: 1 })).toEqual(["1 failed", "2/3 succeeded"])
    expect(texts({ succeeded: 2, retrying: 1, pending: 1 })).toEqual([
      "1 retrying",
      "1 pending",
      "2/4 succeeded",
    ])
  })

  test("does not hold it against what was filtered", () => {
    expect(texts({ succeeded: 2, filtered: 3 })).toEqual(["2/2 succeeded", "3 filtered"])
  })

  test("names every state that the event has deliveries in, the worst first", () => {
    expect(
      deliveryNotes(
        counts({ pending: 1, inFlight: 2, retrying: 3, succeeded: 4, failed: 5, filtered: 6 })
      )
    ).toEqual([
      { state: "FAILED", text: "5 failed" },
      { state: "RETRYING", text: "3 retrying" },
      { state: "IN_FLIGHT", text: "2 in flight" },
      { state: "PENDING", text: "1 pending" },
      { state: "SUCCEEDED", text: "4/15 succeeded" },
      { state: "FILTERED", text: "6 filtered" },
    ])
  })

  test.each([
    [{ failed: 1 }, ["1 failed"]],
    [{ retrying: 2 }, ["2 retrying"]],
    [{ inFlight: 1 }, ["1 in flight"]],
    [{ pending: 3 }, ["3 pending"]],
    [{ filtered: 1 }, ["1 filtered"]],
  ])("says nothing about success where there is none: %j", (some, expected) => {
    expect(texts(some)).toEqual(expected)
  })
})
