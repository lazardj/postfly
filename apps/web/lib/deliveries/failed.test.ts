import { describe, expect, test } from "vitest"

import type { components } from "../api/schema"
import { RANGES } from "../events/filters"
import {
  bulkRetryOf,
  calledBy,
  destinationIn,
  FAILED_EVENTS_PATH,
  RETRY_RANGES,
  retriedMessage,
} from "./failed"

type Destination = components["schemas"]["DestinationView"]

const A = "019b1f6c-9d3e-7a10-b2c4-5d6e7f8091a2"

const destination: Destination = {
  id: A,
  name: "Billing",
  url: "http://127.0.0.1:9000/hook",
  timeoutMs: 10_000,
  maxConcurrency: 10,
  paused: false,
  headerNames: [],
  signingSecretSet: false,
  signingSecretHint: null,
  createdAt: "2026-03-01T09:00:00Z",
  updatedAt: "2026-03-01T09:00:00Z",
}

const refused = (code: string) => ({ error: { code, message: "Refused.", details: {} } })

describe("the destination where deliveries failed", () => {
  test("is what the API answered", () => {
    expect(destinationIn({ data: destination, error: null })).toBe(destination)
  })

  test("is on its way until the API answers", () => {
    expect(destinationIn({ data: undefined, error: null })).toBeUndefined()
  })

  test("is none when the API has none with the id", () => {
    expect(destinationIn({ data: undefined, error: refused("not_found") })).toBeNull()
    // Gone since the page asked for it the last time.
    expect(destinationIn({ data: destination, error: refused("not_found") })).toBeNull()
  })

  test("is not known when the API said something else, or nothing", () => {
    expect(destinationIn({ data: undefined, error: refused("internal_error") })).toBeUndefined()
    expect(destinationIn({ data: undefined, error: new TypeError("Failed to fetch") })).toBe(
      undefined
    )
  })

  test("is called by its name, or by the start of its id", () => {
    expect(calledBy(destination, A)).toBe("Billing")
    expect(calledBy(null, A)).toBe("destination 019b1f6c…91a2")
    expect(calledBy(undefined, A)).toBe("destination 019b1f6c…91a2")
  })
})

describe("the list of events with a failed delivery", () => {
  test("is the list of events, narrowed by the state", () => {
    expect(FAILED_EVENTS_PATH).toBe("/events?state=FAILED")
  })
})

describe("a retry of the failed deliveries to a destination", () => {
  const now = Date.parse("2026-03-02T12:00:00Z")

  test("can take all of them, or those of a while that the list of events knows", () => {
    expect(RETRY_RANGES.map((range) => range.value)).toEqual([
      "all",
      ...RANGES.map((range) => range.value),
    ])
    expect(RETRY_RANGES.map((range) => range.label)).toEqual([
      "All of them",
      "Failed in the last 15 minutes",
      "Failed in the last hour",
      "Failed in the last 24 hours",
      "Failed in the last 7 days",
    ])
  })

  test("names the destination and nothing else for all of them", () => {
    expect(bulkRetryOf(A, "all", now)).toEqual({ destinationId: A })
  })

  test.each([
    ["15m", "2026-03-02T11:45:00.000Z"],
    ["1h", "2026-03-02T11:00:00.000Z"],
    ["24h", "2026-03-01T12:00:00.000Z"],
    ["7d", "2026-02-23T12:00:00.000Z"],
  ] as const)("reaches back from the time of the request for %s", (range, from) => {
    expect(bulkRetryOf(A, range, now)).toEqual({ destinationId: A, from })
  })

  test("says how many deliveries are on the way again", () => {
    expect(retriedMessage(1, "Billing", "all")).toBe("1 delivery to Billing is on the way again.")
    expect(retriedMessage(3, "Billing", "1h")).toBe("3 deliveries to Billing are on the way again.")
  })

  test("says why nothing was retried", () => {
    expect(retriedMessage(0, "Billing", "all")).toBe(
      "Nothing was retried: every delivery to Billing that failed was sent again already."
    )
    expect(retriedMessage(0, "Billing", "24h")).toBe(
      "Nothing was retried: no delivery to Billing failed in the last 24 hours that was not " +
        "sent again already."
    )
  })
})
