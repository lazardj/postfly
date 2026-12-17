import { describe, expect, test } from "vitest"

import { MINUTE, minuteOf, untilNextMinute } from "./clock"

describe("the minute of a moment", () => {
  const start = Date.parse("2026-12-17T18:42:00Z")

  test("starts at its first millisecond", () => {
    expect(minuteOf(start)).toBe(start)
  })

  test("is the same for every moment of the minute", () => {
    expect(minuteOf(start + 1)).toBe(start)
    expect(minuteOf(start + 59_999)).toBe(start)
  })

  test("is the next one a minute later", () => {
    expect(minuteOf(start + MINUTE)).toBe(start + MINUTE)
  })
})

describe("the wait for the next minute", () => {
  const start = Date.parse("2026-12-17T18:42:00Z")

  test("is a whole minute at the start of one", () => {
    expect(untilNextMinute(start)).toBe(MINUTE)
  })

  test("is what is left of the minute", () => {
    expect(untilNextMinute(start + 45_000)).toBe(15_000)
    expect(untilNextMinute(start + 59_999)).toBe(1)
  })

  test("ends at the start of a minute", () => {
    const now = start + 12_345

    expect(minuteOf(now + untilNextMinute(now))).toBe(now + untilNextMinute(now))
  })
})
