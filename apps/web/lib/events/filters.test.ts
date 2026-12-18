import { describe, expect, test } from "vitest"

import {
  type EventFilters,
  filtersIn,
  isNarrowed,
  NO_FILTERS,
  PAGE_SIZE,
  queryOf,
  RANGES,
  searchOf,
} from "./filters"

const SOURCE = "0193a6b2-7c1e-7000-8000-000000000001"
const read = (search: string) => filtersIn(new URLSearchParams(search))

describe("the filters in an address", () => {
  test("are none for an address without a query string", () => {
    expect(read("")).toEqual(NO_FILTERS)
  })

  test("are the source, the state, the range and the search that it names", () => {
    expect(read(`?source=${SOURCE}&state=FAILED&range=1h&q=order-17`)).toEqual({
      source: SOURCE,
      state: "FAILED",
      range: "1h",
      q: "order-17",
    })
  })

  test("are read with what a search can have in it", () => {
    expect(read("?q=a%26b%3Dc+d%2B%25").q).toBe("a&b=c d+%")
    expect(read("?q=%C3%A4%20%F0%9F%90%A6").q).toBe("ä 🐦")
  })

  test("count an empty value as no filter", () => {
    expect(read("?source=&state=&range=&q=")).toEqual(NO_FILTERS)
  })

  test.each(RANGES.map((range) => range.value))("know the range %s", (range) => {
    expect(read(`?range=${range}`).range).toBe(range)
  })

  test.each(["2h", "1H", "forever", "15", "1h "])("know no range %j", (range) => {
    expect(read(`?range=${encodeURIComponent(range)}`).range).toBe(null)
  })

  test("take a source and a state as they are, for the API to judge", () => {
    expect(read("?source=not-an-id&state=BROKEN")).toEqual({
      ...NO_FILTERS,
      source: "not-an-id",
      state: "BROKEN",
    })
  })

  test("are the first of two with one name", () => {
    expect(read("?state=FAILED&state=PENDING").state).toBe("FAILED")
  })

  test("pass over what is not a filter", () => {
    expect(read("?page=3&cursor=abc&limit=1")).toEqual(NO_FILTERS)
  })
})

describe("the query string of filters", () => {
  test("is nothing for no filters", () => {
    expect(searchOf(NO_FILTERS)).toBe("")
  })

  test("names each filter that is set, always in one order", () => {
    expect(searchOf({ q: "x", range: "24h", state: "FAILED", source: SOURCE })).toBe(
      `?source=${SOURCE}&state=FAILED&range=24h&q=x`
    )
    expect(searchOf({ ...NO_FILTERS, state: "RETRYING" })).toBe("?state=RETRYING")
  })

  test.each<EventFilters>([
    NO_FILTERS,
    { source: SOURCE, state: "FAILED", range: "15m", q: "order 17" },
    { ...NO_FILTERS, q: "a&b=c d+%#?" },
    { ...NO_FILTERS, q: "ä 🐦  " },
    { ...NO_FILTERS, q: "?q=1&source=2" },
    { ...NO_FILTERS, range: "7d" },
  ])("is read back as the same filters: %j", (filters) => {
    expect(read(searchOf(filters))).toEqual(filters)
  })

  test("keeps a search out of the other filters", () => {
    const params = new URLSearchParams(searchOf({ ...NO_FILTERS, q: "x&state=FAILED" }))

    expect([...params.keys()]).toEqual(["q"])
  })
})

describe("whether the list is narrowed", () => {
  test("is no for no filters", () => {
    expect(isNarrowed(NO_FILTERS)).toBe(false)
  })

  test.each<Partial<EventFilters>>([
    { source: SOURCE },
    { state: "FAILED" },
    { range: "1h" },
    { q: "x" },
  ])("is yes for %j", (some) => {
    expect(isNarrowed({ ...NO_FILTERS, ...some })).toBe(true)
  })
})

describe("what the API is asked for", () => {
  const now = Date.parse("2026-12-17T18:42:00Z")

  test("is a page of the newest events for no filters", () => {
    expect(queryOf(NO_FILTERS, now, null)).toEqual({ limit: PAGE_SIZE })
  })

  test("is a page of 50", () => {
    expect(PAGE_SIZE).toBe(50)
  })

  test("has the source, the state and the search as they are", () => {
    expect(
      queryOf({ source: SOURCE, state: "FAILED", range: null, q: " a b " }, now, null)
    ).toEqual({
      source: SOURCE,
      state: "FAILED",
      q: " a b ",
      limit: PAGE_SIZE,
    })
  })

  test.each([
    ["15m", "2026-12-17T18:27:00.000Z"],
    ["1h", "2026-12-17T17:42:00.000Z"],
    ["24h", "2026-12-16T18:42:00.000Z"],
    ["7d", "2026-12-10T18:42:00.000Z"],
  ] as const)("reaches back %s from now", (range, from) => {
    expect(queryOf({ ...NO_FILTERS, range }, now, null)).toEqual({ from, limit: PAGE_SIZE })
  })

  test("has no end: what arrives now belongs to the last while", () => {
    expect(queryOf({ ...NO_FILTERS, range: "1h" }, now, null)).not.toHaveProperty("to")
  })

  test("starts at the cursor, with the filters as they were", () => {
    expect(queryOf({ ...NO_FILTERS, state: "FAILED" }, now, "abc")).toEqual({
      state: "FAILED",
      cursor: "abc",
      limit: PAGE_SIZE,
    })
  })

  test("names only what it asks for", () => {
    const query = queryOf(NO_FILTERS, now, null)

    expect(Object.keys(query)).toEqual(["limit"])
    expect(Object.values(query)).not.toContain(undefined)
  })
})
