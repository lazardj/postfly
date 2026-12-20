import { describe, expect, test } from "vitest"

import { formatBytes, formatDays, formatDuration, formatTime, shortId } from "./format"

describe("a short id", () => {
  test("has the start and the end of the id", () => {
    expect(shortId("0193a6b2-7c1e-7000-8000-1a2b3c4d5e6f")).toBe("0193a6b2…5e6f")
  })

  test("tells apart two events of one moment, which start the same", () => {
    const first = shortId("0193a6b2-7c1e-7000-8000-1a2b3c4d5e6f")
    const second = shortId("0193a6b2-7c1e-7000-8000-1a2b3c4d0000")

    expect(first).not.toBe(second)
  })

  test("is the id itself if that is short", () => {
    expect(shortId("abc")).toBe("abc")
    expect(shortId("")).toBe("")
    expect(shortId("1234567890123")).toBe("1234567890123")
    expect(shortId("12345678901234")).toBe("12345678…1234")
  })
})

describe("a number of bytes", () => {
  test.each([
    [0, "0 B"],
    [1, "1 B"],
    [512, "512 B"],
    [999, "999 B"],
    [1000, "1.0 kB"],
    [1536, "1.5 kB"],
    [9949, "9.9 kB"],
    [9950, "10 kB"],
    [12_345, "12 kB"],
    [999_499, "999 kB"],
    [999_500, "1.0 MB"],
    [1_048_576, "1.0 MB"],
    [25_000_000, "25 MB"],
    [3_000_000_000, "3.0 GB"],
    [5_000_000_000_000, "5000 GB"],
  ])("%d is %s", (bytes, expected) => {
    expect(formatBytes(bytes)).toBe(expected)
  })
})

describe("a moment on the screen", () => {
  const now = Date.parse("2026-12-17T20:00:00Z")
  const inUtc = { locale: "en-US", timeZone: "UTC" }

  test("has the day and the time with its seconds", () => {
    expect(formatTime("2026-12-17T18:42:07.123Z", now, inUtc)).toBe("Dec 17, 18:42:07")
  })

  test("counts the hours to 23, also after midnight", () => {
    expect(formatTime("2026-12-17T00:05:09Z", now, inUtc)).toBe("Dec 17, 00:05:09")
    expect(formatTime("2026-12-17T13:05:09Z", now, inUtc)).toBe("Dec 17, 13:05:09")
  })

  test("is in the time of the place", () => {
    const inBelgrade = { locale: "en-US", timeZone: "Europe/Belgrade" }

    expect(formatTime("2026-12-17T23:30:00Z", now, inBelgrade)).toBe("Dec 18, 00:30:00")
  })

  test("has the year if that is another one", () => {
    expect(formatTime("2025-12-31T23:59:59Z", now, inUtc)).toBe("Dec 31, 2025, 23:59:59")
  })

  test("goes by the year of the place", () => {
    const inTokyo = { locale: "en-US", timeZone: "Asia/Tokyo" }
    const newYear = Date.parse("2027-01-01T00:30:00+09:00")

    // In Tokyo both moments are in 2027. In UTC the first one is still in 2026.
    expect(formatTime("2026-12-31T15:10:00Z", newYear, inTokyo)).toBe("Jan 1, 00:10:00")
  })

  test("has the year by the calendar of the place, wherever the test runs", () => {
    // On the Line Islands, 14 hours ahead of UTC, the new year has begun between the two
    // moments. Nowhere that a test runs has it.
    const onKiritimati = { locale: "en-US", timeZone: "Pacific/Kiritimati" }
    const before = Date.parse("2026-12-31T08:00:00Z")

    expect(formatTime("2026-12-31T12:00:00Z", before, onKiritimati)).toBe("Jan 1, 2027, 02:00:00")
  })

  test("is written as the language of the reader writes it", () => {
    expect(formatTime("2026-12-17T18:42:07Z", now, { locale: "de-DE", timeZone: "UTC" })).toBe(
      "17. Dez., 18:42:07"
    )
  })

  test("is the text itself if that is no time", () => {
    expect(formatTime("soon", now, inUtc)).toBe("soon")
  })
})

describe("how long something took", () => {
  test.each([
    [0, "0 ms"],
    [1, "1 ms"],
    [132, "132 ms"],
    [999, "999 ms"],
    [12.6, "13 ms"],
    [999.6, "1.0 s"],
    [1000, "1.0 s"],
    [1234, "1.2 s"],
    [9949, "9.9 s"],
    [9950, "10 s"],
    [10_000, "10 s"],
    [60_000, "60 s"],
  ])("%d ms is %s", (milliseconds, expected) => {
    expect(formatDuration(milliseconds)).toBe(expected)
  })
})

describe("a number of days", () => {
  test.each([
    [1, "1 day"],
    [2, "2 days"],
    [90, "90 days"],
    [3650, "3650 days"],
  ])("%d is %s", (days, expected) => {
    expect(formatDays(days)).toBe(expected)
  })
})
