import type { operations } from "../api/schema"
import { MINUTE } from "../clock"

/** What the list of events can be asked for. */
export type EventQuery = NonNullable<operations["listEvents"]["parameters"]["query"]>

/** The times that the list can be narrowed to: the events of the last while. */
export const RANGES = [
  { value: "15m", label: "Last 15 minutes", minutes: 15 },
  { value: "1h", label: "Last hour", minutes: 60 },
  { value: "24h", label: "Last 24 hours", minutes: 24 * 60 },
  { value: "7d", label: "Last 7 days", minutes: 7 * 24 * 60 },
] as const

export type Range = (typeof RANGES)[number]["value"]

/**
 * What the list of events is narrowed by. It is in the address of the page, so that a reload,
 * a link and the way back from the sign-in page all lead to the same list.
 */
export interface EventFilters {
  /** The id of a source. */
  source: string | null
  /** A state that a delivery of the event is in. */
  state: string | null
  /** How far back the list goes. */
  range: Range | null
  /** An id, a dedupe key or the value of a header. */
  q: string | null
}

export const NO_FILTERS: EventFilters = { source: null, state: null, range: null, q: null }

/** How many events a page of the list has. */
export const PAGE_SIZE = 50

const isRange = (value: string | null): value is Range =>
  RANGES.some((range) => range.value === value)

/**
 * The filters that an address names: `?source=...&state=FAILED&range=1h&q=...`.
 *
 * A source, a state and a search are taken as they are, and the API says what it thinks of
 * them. The range is a word of this page. One that it does not know narrows nothing.
 */
export function filtersIn(params: URLSearchParams): EventFilters {
  const range = params.get("range")
  return {
    source: params.get("source") || null,
    state: params.get("state") || null,
    range: isRange(range) ? range : null,
    q: params.get("q") || null,
  }
}

/** The query string that names these filters, with its question mark, or nothing for none. */
export function searchOf(filters: EventFilters): string {
  const params = new URLSearchParams()
  for (const name of ["source", "state", "range", "q"] as const) {
    const value = filters[name]
    if (value) {
      params.set(name, value)
    }
  }
  const search = params.toString()
  return search ? `?${search}` : ""
}

/** Whether the list is narrowed by anything. */
export function isNarrowed(filters: EventFilters): boolean {
  return searchOf(filters) !== ""
}

/**
 * What to ask the API for: a page of the events that fit the filters.
 *
 * @param now the current time. A range reaches back from it.
 * @param cursor the place in the list where the page starts, or `null` for the newest events
 */
export function queryOf(filters: EventFilters, now: number, cursor: string | null): EventQuery {
  const range = RANGES.find((known) => known.value === filters.range)
  return {
    ...(filters.source ? { source: filters.source } : {}),
    // Whatever the address says. The API refuses a state that is none, and says so.
    ...(filters.state ? { state: filters.state as EventQuery["state"] } : {}),
    ...(range ? { from: new Date(now - range.minutes * MINUTE).toISOString() } : {}),
    ...(filters.q ? { q: filters.q } : {}),
    ...(cursor ? { cursor } : {}),
    limit: PAGE_SIZE,
  }
}
