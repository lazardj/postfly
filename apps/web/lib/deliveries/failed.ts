import { apiProblem } from "../api/errors"
import type { components } from "../api/schema"
import { MINUTE } from "../clock"
import { NO_FILTERS, RANGES, type Range, searchOf } from "../events/filters"
import { shortId } from "../format"

type BulkRetry = components["schemas"]["BulkRetry"]
type Destination = components["schemas"]["DestinationView"]

/** The list of events, narrowed to those with a delivery that failed. */
export const FAILED_EVENTS_PATH = `/events${searchOf({ ...NO_FILTERS, state: "FAILED" })}`

/**
 * The destination that the API answered with, `null` if it has none with the id, or
 * `undefined` while the answer is on its way or if it did not say.
 */
export function destinationIn(answer: {
  data?: Destination
  error: unknown
}): Destination | null | undefined {
  return apiProblem(answer.error)?.code === "not_found" ? null : answer.data
}

/** What the words of the page call a destination: its name, or the start of its id. */
export function calledBy(destination: Destination | null | undefined, id: string): string {
  return destination?.name ?? `destination ${shortId(id)}`
}

/** Which of the failed deliveries to a destination a retry sends again: all, or those of the
 * last while. The whiles are the ones that the list of events can be narrowed to. */
export type RetryRange = "all" | Range

export const RETRY_RANGES: { value: RetryRange; label: string }[] = [
  { value: "all", label: "All of them" },
  ...RANGES.map((range) => ({
    value: range.value,
    label: `Failed in the ${range.label.toLowerCase()}`,
  })),
]

/** The while that a retry reaches back over, or `undefined` for all of the failed deliveries. */
const whileOf = (range: RetryRange) => RANGES.find((known) => known.value === range)

/**
 * The request that retries the failed deliveries to a destination.
 *
 * @param now the time of the request. A range reaches back from it.
 */
export function bulkRetryOf(destinationId: string, range: RetryRange, now: number): BulkRetry {
  const back = whileOf(range)
  return back === undefined
    ? { destinationId }
    : { destinationId, from: new Date(now - back.minutes * MINUTE).toISOString() }
}

/** What a retry did, in the words of the page. */
export function retriedMessage(retried: number, destination: string, range: RetryRange): string {
  if (retried === 0) {
    const back = whileOf(range)
    return back === undefined
      ? `Nothing was retried: every delivery to ${destination} that failed was sent again ` +
          "already."
      : `Nothing was retried: no delivery to ${destination} failed in the ` +
          `${back.label.toLowerCase()} that was not sent again already.`
  }
  return retried === 1
    ? `1 delivery to ${destination} is on the way again.`
    : `${retried} deliveries to ${destination} are on the way again.`
}
