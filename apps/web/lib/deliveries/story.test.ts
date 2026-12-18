import { readFileSync } from "node:fs"

import { describe, expect, test } from "vitest"

import { DELIVERY_STATES } from "./states"
import {
  canRetry,
  type Delivery,
  isUnderWay,
  loneError,
  originNote,
  replayNote,
  storyOf,
} from "./story"

const document = JSON.parse(
  readFileSync(new URL("../api/openapi.json", import.meta.url), "utf8")
) as { components: { schemas: { DeliveryOrigin: { enum: string[] } } } }

const delivery = (id: string, some: Partial<Delivery> = {}): Delivery => ({
  id,
  connectionId: "c1",
  destinationId: "d1",
  state: "SUCCEEDED",
  origin: "ingest",
  replayOf: null,
  attemptCount: 0,
  nextAttemptAt: null,
  lastStatus: null,
  lastError: null,
  createdAt: "2026-12-17T18:42:07Z",
  updatedAt: "2026-12-17T18:42:07Z",
  attempts: [],
  ...some,
})

const attempt = (error: string | null): Delivery["attempts"][number] => ({
  id: "a",
  attemptNumber: 1,
  attemptedAt: "2026-12-17T18:42:07Z",
  statusCode: null,
  durationMs: 10,
  responseHeaders: null,
  responseSnippet: null,
  error,
})

describe("a delivery that is not at an end", () => {
  test.each(["PENDING", "IN_FLIGHT", "RETRYING"] as const)("is one that is %s", (state) => {
    expect(isUnderWay({ state })).toBe(true)
  })

  test.each(["SUCCEEDED", "FAILED", "FILTERED"] as const)("is not one that is %s", (state) => {
    expect(isUnderWay({ state })).toBe(false)
  })

  test("is said of every state that the web app knows", () => {
    const underWay = DELIVERY_STATES.filter((state) => isUnderWay({ state }))

    expect(underWay.length + 3).toBe(DELIVERY_STATES.length)
  })
})

describe("the story of the deliveries of an event", () => {
  test("is nothing for an event without deliveries", () => {
    expect(storyOf([])).toEqual([])
  })

  test("numbers them from 1, the oldest first", () => {
    const story = storyOf([delivery("a"), delivery("b"), delivery("c")])

    expect(story.map((step) => [step.delivery.id, step.number])).toEqual([
      ["a", 1],
      ["b", 2],
      ["c", 3],
    ])
  })

  test("says what a delivery repeats and what repeats it", () => {
    const story = storyOf([
      delivery("a", { state: "FAILED" }),
      delivery("b"),
      delivery("c", { origin: "manual_retry", replayOf: "a" }),
    ])

    expect(story.map((step) => [step.repeats, step.repeatedBy])).toEqual([
      [null, 3],
      [null, null],
      [1, null],
    ])
  })

  test("follows a delivery that was sent again and again, one step at a time", () => {
    const story = storyOf([
      delivery("a"),
      delivery("b", { origin: "replay", replayOf: "a" }),
      delivery("c", { origin: "replay", replayOf: "b" }),
    ])

    expect(story.map((step) => [step.repeats, step.repeatedBy])).toEqual([
      [null, 2],
      [1, 3],
      [2, null],
    ])
  })

  test("names the latest of two deliveries that repeat one", () => {
    const story = storyOf([
      delivery("a"),
      delivery("b", { origin: "replay", replayOf: "a" }),
      delivery("c", { origin: "replay", replayOf: "a" }),
    ])

    expect(story[0]?.repeatedBy).toBe(3)
  })

  test("says nothing of a delivery that is repeated and not among them", () => {
    const [step] = storyOf([delivery("b", { origin: "replay", replayOf: "gone" })])

    expect(step?.repeats).toBe(null)
  })
})

describe("a delivery that can be retried", () => {
  const stepOf = (state: Delivery["state"], repeated: boolean) => {
    const failed = delivery("a", { state })
    const story = storyOf(
      repeated ? [failed, delivery("b", { origin: "replay", replayOf: "a" })] : [failed]
    )
    return story[0]!
  }

  test("is one that failed and that nothing repeats", () => {
    expect(canRetry(stepOf("FAILED", false))).toBe(true)
  })

  test("is not one that was sent again already", () => {
    expect(canRetry(stepOf("FAILED", true))).toBe(false)
  })

  test.each(DELIVERY_STATES.filter((state) => state !== "FAILED"))(
    "is not one that is %s",
    (state) => {
      expect(canRetry(stepOf(state, false))).toBe(false)
    }
  )
})

describe("what a delivery is besides the first one", () => {
  const noteOf = (origin: Delivery["origin"], repeats: boolean) =>
    originNote(
      storyOf([delivery("a"), delivery("b", { origin, replayOf: repeats ? "a" : null })])[1]!
    )

  test("is nothing for the delivery that the arriving event got", () => {
    expect(noteOf("ingest", false)).toBe(null)
  })

  test("is a replay or a retry, of the delivery that it repeats", () => {
    expect(noteOf("replay", true)).toBe("Replay of #1")
    expect(noteOf("manual_retry", true)).toBe("Retry of #1")
  })

  test("is a replay of nothing through a connection that had no delivery yet", () => {
    expect(noteOf("replay", false)).toBe("Replay")
  })

  test("is said of every origin that the API has", () => {
    for (const origin of document.components.schemas.DeliveryOrigin.enum) {
      const note = noteOf(origin as Delivery["origin"], true)

      expect(note === null ? origin : note, origin).toMatch(/^(ingest|[A-Z][a-z]+ of #1)$/)
    }
    expect(document.components.schemas.DeliveryOrigin.enum).toHaveLength(3)
  })

  test("is nothing for an origin that the web app does not know yet", () => {
    expect(noteOf("later" as Delivery["origin"], true)).toBe(null)
  })
})

describe("what went wrong with a delivery that no attempt says", () => {
  test("is nothing for a delivery that nothing went wrong with", () => {
    expect(loneError(delivery("a"))).toBe(null)
  })

  test("is nothing when the last attempt says the same", () => {
    const failed = delivery("a", {
      lastError: "The destination did not answer within 100 ms.",
      attempts: [
        attempt("Something else."),
        attempt("The destination did not answer within 100 ms."),
      ],
    })

    expect(loneError(failed)).toBe(null)
  })

  test("is what the delivery says when its last attempt says something else", () => {
    const cutOff = delivery("a", {
      lastError: "The attempt was cut off.",
      attempts: [attempt("The destination did not answer within 100 ms.")],
    })

    expect(loneError(cutOff)).toBe("The attempt was cut off.")
  })

  test("is what the delivery says when it has no attempt", () => {
    expect(loneError(delivery("a", { lastError: "The attempt was cut off." }))).toBe(
      "The attempt was cut off."
    )
  })
})

describe("what is said after a replay", () => {
  const stored = (...states: Delivery["state"][]) => states.map((state) => ({ state }))

  test("is how many deliveries are on their way", () => {
    expect(replayNote(stored("PENDING"))).toBe("1 delivery is on the way.")
    expect(replayNote(stored("PENDING", "PENDING", "PENDING"))).toBe("3 deliveries are on the way.")
  })

  test("says how many connections kept the event out", () => {
    expect(replayNote(stored("PENDING", "FILTERED"))).toBe(
      "1 delivery is on the way. 1 connection keeps the event out with filter rules."
    )
    expect(replayNote(stored("PENDING", "PENDING", "FILTERED", "FILTERED"))).toBe(
      "2 deliveries are on the way. 2 connections keep the event out with filter rules."
    )
  })

  test("says that nothing is sent when every connection kept the event out", () => {
    expect(replayNote(stored("FILTERED"))).toBe(
      "Nothing is sent. 1 connection keeps the event out with filter rules."
    )
  })
})
