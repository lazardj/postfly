import type { components } from "../api/schema"
import type { DeliveryState } from "../deliveries/states"
import { NO_FILTERS, searchOf } from "../events/filters"
import { FAILED_DELIVERIES_PATH } from "../navigation"

type Stats = components["schemas"]["Stats"]

/** A number of the dashboard: how many deliveries are in a state right now. */
export interface NowNumber {
  state: DeliveryState
  count: number
  /** What the deliveries in the state are doing, whatever their number. */
  caption: string
  /** Where they are: the page that shows them. */
  href: string
}

/** The list of events, narrowed to those with a delivery in the state. */
const eventsIn = (state: DeliveryState) => `/events${searchOf({ ...NO_FILTERS, state })}`

/**
 * The deliveries that are not at an end yet, and those that failed and that nothing repeats, as
 * `/api/stats` counts them: what is being sent right now first, then what waits for its first
 * attempt and what waits for another one, and what failed last.
 *
 * The failed ones lead to their page, which counts them as these do. The others lead to the
 * events that have a delivery in the state: an event can have several.
 */
export function nowNumbers(stats: Stats): NowNumber[] {
  return [
    {
      state: "IN_FLIGHT",
      count: stats.queue.inFlight,
      caption: "Being sent right now",
      href: eventsIn("IN_FLIGHT"),
    },
    {
      state: "PENDING",
      count: stats.queue.pending,
      caption: "Waiting for their first attempt",
      href: eventsIn("PENDING"),
    },
    {
      state: "RETRYING",
      count: stats.queue.retrying,
      caption: "Waiting for another attempt",
      href: eventsIn("RETRYING"),
    },
    {
      state: "FAILED",
      count: stats.failed.total,
      caption: "Out of attempts, and not sent again",
      href: FAILED_DELIVERIES_PATH,
    },
  ]
}
