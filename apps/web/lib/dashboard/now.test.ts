import { describe, expect, test } from "vitest"

import type { components } from "../api/schema"
import { STATE_LABELS } from "../deliveries/states"
import { filtersIn } from "../events/filters"
import { FAILED_DELIVERIES_PATH } from "../navigation"
import { type NowNumber, nowNumbers } from "./now"

type Stats = components["schemas"]["Stats"]

/** Stats with a number of its own for each state, so that none is taken for another. */
const STATS: Stats = {
  queue: { pending: 4, inFlight: 3, retrying: 2 },
  failed: {
    total: 1,
    byDestination: [
      {
        destinationId: "019b1f6c-9d3e-7a10-b2c4-5d6e7f8091a2",
        count: 1,
        firstFailedAt: "2026-03-01T09:14:07.120Z",
        lastFailedAt: "2026-03-01T09:14:07.120Z",
      },
    ],
  },
}

const failedOf = (numbers: NowNumber[]) => numbers.find((number) => number.state === "FAILED")

describe("the numbers of right now", () => {
  test("are those of the stats, each at its state", () => {
    expect(nowNumbers(STATS).map(({ state, count }) => [state, count])).toEqual([
      ["IN_FLIGHT", 3],
      ["PENDING", 4],
      ["RETRYING", 2],
      ["FAILED", 1],
    ])
  })

  test("come from what is being sent right now to what failed", () => {
    expect(nowNumbers(STATS).map((number) => STATE_LABELS[number.state])).toEqual([
      "In flight",
      "Pending",
      "Retrying",
      "Failed",
    ])
  })

  test("count all that failed, not only those at the first destination", () => {
    const stats: Stats = { ...STATS, failed: { total: 7, byDestination: [] } }

    expect(failedOf(nowNumbers(stats))?.count).toBe(7)
  })

  test("lead the failed deliveries to their page, which counts them as the stats do", () => {
    expect(failedOf(nowNumbers(STATS))?.href).toBe(FAILED_DELIVERIES_PATH)
  })

  test.each(["RETRYING", "IN_FLIGHT", "PENDING"] as const)(
    "lead %s to the events with a delivery in that state, and narrow them by nothing else",
    (state) => {
      const href = nowNumbers(STATS).find((number) => number.state === state)?.href ?? ""
      const url = new URL(href, "http://postfly.invalid")

      expect(url.pathname).toBe("/events")
      expect(filtersIn(url.searchParams)).toEqual({
        source: null,
        state,
        range: null,
        q: null,
      })
    }
  )
})
