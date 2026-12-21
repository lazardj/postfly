import { describe, expect, test } from "vitest"

import {
  type Activity,
  attemptBars,
  browserTimeZone,
  dayStarts,
  DEFAULT_PERIOD,
  firstOf,
  partLabel,
  partSpan,
  partsOf,
  periodIn,
  periodLabel,
  PERIODS,
  RESULTS,
  searchOfPeriod,
  successRate,
  topOf,
  totalAttempts,
  totalWebhooks,
  webhookBars,
  webhooksBySource,
} from "./activity"

const BERLIN = { locale: "en-US", timeZone: "Europe/Berlin" }
const ORDERS = "019b1f6c-7d2a-7c40-9e1b-3a4b5c6d7e8f"
const INVOICES = "019b1f6c-8e1f-7b20-a3d5-6e7f8091a2b3"
const NONE = { succeeded: 0, otherStatus: 0, noAnswer: 0 }

/** Three hours of Berlin, 13:00 to 16:00 there on 1 March 2026. */
const ACTIVITY: Activity = {
  period: "24h",
  timeZone: "Europe/Berlin",
  parts: [
    {
      start: "2026-03-01T12:00:00Z",
      end: "2026-03-01T13:00:00Z",
      events: [{ sourceId: ORDERS, count: 2 }],
      attempts: NONE,
    },
    { start: "2026-03-01T13:00:00Z", end: "2026-03-01T14:00:00Z", events: [], attempts: NONE },
    {
      start: "2026-03-01T14:00:00Z",
      end: "2026-03-01T15:00:00Z",
      events: [
        { sourceId: INVOICES, count: 5 },
        { sourceId: ORDERS, count: 1 },
      ],
      attempts: NONE,
    },
  ],
}

describe("the period", () => {
  test("is the last 24 hours, by the hour, unless the address names another", () => {
    expect(DEFAULT_PERIOD).toBe("24h")
    expect(periodIn(new URLSearchParams())).toBe("24h")
    expect(periodIn(new URLSearchParams("period=7d"))).toBe("7d")
    expect(periodIn(new URLSearchParams("period=30d"))).toBe("30d")
  })

  test.each(["1h", "7D", "", "week"])("is the first one for a period it does not know: %j", (p) => {
    expect(periodIn(new URLSearchParams({ period: p }))).toBe(DEFAULT_PERIOD)
  })

  test("is in the address unless it is the first one", () => {
    expect(searchOfPeriod("24h")).toBe("")
    expect(searchOfPeriod("7d")).toBe("?period=7d")
    for (const { value } of PERIODS) {
      expect(periodIn(new URLSearchParams(searchOfPeriod(value)))).toBe(value)
    }
  })

  test("is one of those that the API takes, in the order of its document", async () => {
    const document = (await import("../api/openapi.json")).default as unknown as {
      paths: Record<string, { get: { parameters: { name: string; schema: { enum: string[] } }[] } }>
    }
    const period = document.paths["/api/stats/activity"]?.get.parameters.find(
      (parameter) => parameter.name === "period"
    )

    expect(PERIODS.map((known) => known.value)).toEqual(period?.schema.enum)
  })

  test("is called by its words and its parts", () => {
    expect(periodLabel("24h")).toBe("Last 24 hours")
    expect(partsOf("24h")).toBe("by the hour")
    expect(periodLabel("7d")).toBe("Last 7 days")
    expect(partsOf("7d")).toBe("in parts of 6 hours")
    expect(periodLabel("30d")).toBe("Last 30 days")
    expect(partsOf("30d")).toBe("by the day")
  })
})

describe("the webhooks of a period", () => {
  test("are a bar for each part, with all the webhooks of its sources", () => {
    expect(webhookBars(ACTIVITY)).toEqual([
      { start: "2026-03-01T12:00:00Z", end: "2026-03-01T13:00:00Z", webhooks: 2 },
      { start: "2026-03-01T13:00:00Z", end: "2026-03-01T14:00:00Z", webhooks: 0 },
      { start: "2026-03-01T14:00:00Z", end: "2026-03-01T15:00:00Z", webhooks: 6 },
    ])
  })

  test("add up to the webhooks of the period", () => {
    expect(totalWebhooks(ACTIVITY)).toBe(8)
    expect(totalWebhooks({ ...ACTIVITY, parts: [] })).toBe(0)
  })

  test("are counted for each source over the whole period, the source with the most first", () => {
    expect(webhooksBySource(ACTIVITY)).toEqual([
      { sourceId: INVOICES, count: 5 },
      { sourceId: ORDERS, count: 3 },
    ])
  })

  test("of two sources with as many come in the order of their ids", () => {
    const even: Activity = {
      ...ACTIVITY,
      parts: [
        {
          ...ACTIVITY.parts[0]!,
          events: [
            { sourceId: INVOICES, count: 1 },
            { sourceId: ORDERS, count: 1 },
          ],
        },
      ],
    }

    expect(webhooksBySource(even).map((source) => source.sourceId)).toEqual([ORDERS, INVOICES])
  })

  test("of the sources after the first ones are counted together", () => {
    const totals = [
      { sourceId: "a", count: 9 },
      { sourceId: "b", count: 5 },
      { sourceId: "c", count: 2 },
      { sourceId: "d", count: 1 },
    ]

    expect(firstOf(totals, 2)).toEqual({
      first: totals.slice(0, 2),
      others: { sources: 2, count: 3 },
    })
    expect(firstOf(totals, 8)).toEqual({ first: totals, others: { sources: 0, count: 0 } })
  })
})

describe("the attempts of a period", () => {
  const tried: Activity = {
    ...ACTIVITY,
    parts: [
      { ...ACTIVITY.parts[0]!, attempts: { succeeded: 7, otherStatus: 2, noAnswer: 1 } },
      { ...ACTIVITY.parts[1]!, attempts: NONE },
      { ...ACTIVITY.parts[2]!, attempts: { succeeded: 3, otherStatus: 0, noAnswer: 0 } },
    ],
  }

  test("are a bar for each part, with what they came to", () => {
    expect(attemptBars(tried)).toEqual([
      {
        start: "2026-03-01T12:00:00Z",
        end: "2026-03-01T13:00:00Z",
        succeeded: 7,
        otherStatus: 2,
        noAnswer: 1,
      },
      { start: "2026-03-01T13:00:00Z", end: "2026-03-01T14:00:00Z", ...NONE },
      {
        start: "2026-03-01T14:00:00Z",
        end: "2026-03-01T15:00:00Z",
        succeeded: 3,
        otherStatus: 0,
        noAnswer: 0,
      },
    ])
  })

  test("add up over the whole period", () => {
    expect(totalAttempts(tried)).toEqual({ succeeded: 10, otherStatus: 2, noAnswer: 1, all: 13 })
    expect(totalAttempts({ ...ACTIVITY, parts: [] })).toEqual({ ...NONE, all: 0 })
  })

  test("are every result that the API counts, what succeeded first", async () => {
    const document = (await import("../api/openapi.json")).default as unknown as {
      components: { schemas: Record<string, { properties: Record<string, unknown> }> }
    }

    expect(RESULTS.map((result) => result.key)).toEqual(
      Object.keys(document.components.schemas.Attempts!.properties)
    )
    expect(RESULTS[0].key).toBe("succeeded")
  })

  test("have their round corners at the result that is on top of a bar", () => {
    expect(topOf({ succeeded: 7, otherStatus: 2, noAnswer: 1 })).toBe("noAnswer")
    expect(topOf({ succeeded: 7, otherStatus: 2, noAnswer: 0 })).toBe("otherStatus")
    expect(topOf({ succeeded: 7, otherStatus: 0, noAnswer: 0 })).toBe("succeeded")
    expect(topOf({ succeeded: 0, otherStatus: 0, noAnswer: 4 })).toBe("noAnswer")
    expect(topOf(NONE)).toBeUndefined()
  })
})

describe("the success rate", () => {
  const rate = (succeeded: number, otherStatus = 0, noAnswer = 0) =>
    successRate({ succeeded, otherStatus, noAnswer })

  test("is the share of the attempts that succeeded, with one place after the point", () => {
    expect(rate(1, 1)).toBe("50.0%")
    expect(rate(2, 1)).toBe("66.7%")
    expect(rate(1, 1, 1)).toBe("33.3%")
    expect(rate(978, 20, 2)).toBe("97.8%")
  })

  test("is 100% only when every attempt succeeded, and 0% only when none did", () => {
    expect(rate(5)).toBe("100%")
    expect(rate(9_999, 1)).toBe("99.9%")
    expect(rate(0, 3, 2)).toBe("0%")
    expect(rate(1, 9_999)).toBe("0.1%")
  })

  test("is none without attempts", () => {
    expect(rate(0)).toBeNull()
  })
})

describe("a part", () => {
  test("is written under its bar by its hour, or by its day", () => {
    expect(partLabel("2026-03-01T13:00:00Z", "24h", BERLIN)).toBe("14:00")
    expect(partLabel("2026-03-01T17:00:00Z", "7d", BERLIN)).toBe("Mar 1")
    expect(partLabel("2026-02-28T23:00:00Z", "30d", BERLIN)).toBe("Mar 1")
  })

  test("begins a day where its day is not that of the part before", () => {
    // 6 hours of Berlin from 12:00 on 28 February: its days begin at 23:00 in UTC.
    const parts = [11, 17, 23, 29, 35, 41, 47].map((hour) => ({
      start: new Date(Date.UTC(2026, 1, 28, hour)).toISOString(),
    }))

    expect(dayStarts(parts, "Europe/Berlin")).toEqual([
      "2026-02-28T23:00:00.000Z",
      "2026-03-01T23:00:00.000Z",
    ])
    expect(dayStarts(parts, "UTC")).toEqual(["2026-03-01T05:00:00.000Z"])
    expect(dayStarts([], "UTC")).toEqual([])
  })

  test("is cut by the time zone of the browser", () => {
    expect(browserTimeZone()).toBe(Intl.DateTimeFormat().resolvedOptions().timeZone)
  })

  test("is written whole for its tooltip and its row", () => {
    const hour = { start: "2026-03-01T13:00:00Z", end: "2026-03-01T14:00:00Z" }
    const evening = { start: "2026-03-01T17:00:00Z", end: "2026-03-01T23:00:00Z" }
    const day = { start: "2026-02-28T23:00:00Z", end: "2026-03-01T23:00:00Z" }

    expect(partSpan(hour, "24h", BERLIN)).toBe("Mar 1, 14:00\u2009–\u200915:00")
    expect(partSpan(evening, "7d", BERLIN)).toBe("Mar 1, 18:00\u2009–\u2009Mar 2, 00:00")
    expect(partSpan(day, "30d", BERLIN)).toBe("Sun, Mar 1")
  })

  test("is written in the time zone that it began in, also when the clock goes back", () => {
    // 2:00 in Berlin, the first time, on the day that the clock goes back: a part of 2 hours.
    const twice = { start: "2026-10-25T00:00:00Z", end: "2026-10-25T02:00:00Z" }

    expect(partLabel(twice.start, "24h", BERLIN)).toBe("02:00")
    expect(partSpan(twice, "24h", BERLIN)).toBe("Oct 25, 02:00\u2009–\u200903:00")
  })
})
