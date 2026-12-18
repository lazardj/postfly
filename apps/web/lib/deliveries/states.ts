import type { components } from "../api/schema"

export type DeliveryState = components["schemas"]["DeliveryState"]
export type DeliveryCounts = components["schemas"]["DeliveryCounts"]

/**
 * The states of a delivery, the one that asks for a look first. This is the order in which
 * the list of events says how the deliveries of an event went.
 */
export const DELIVERY_STATES = [
  "FAILED",
  "RETRYING",
  "IN_FLIGHT",
  "PENDING",
  "SUCCEEDED",
  "FILTERED",
] as const satisfies readonly DeliveryState[]

/** What a state is called on the screen. */
export const STATE_LABELS: Record<DeliveryState, string> = {
  FAILED: "Failed",
  RETRYING: "Retrying",
  IN_FLIGHT: "In flight",
  PENDING: "Pending",
  SUCCEEDED: "Succeeded",
  FILTERED: "Filtered",
}

/** How many deliveries of an event are in a state. */
const counted: Record<DeliveryState, (counts: DeliveryCounts) => number> = {
  FAILED: (counts) => counts.failed,
  RETRYING: (counts) => counts.retrying,
  IN_FLIGHT: (counts) => counts.inFlight,
  PENDING: (counts) => counts.pending,
  SUCCEEDED: (counts) => counts.succeeded,
  FILTERED: (counts) => counts.filtered,
}

/** A line about the deliveries of an event that are in one state. */
export interface DeliveryNote {
  state: DeliveryState
  text: string
}

/**
 * What the list says about the deliveries of an event: a note for each state that it has
 * deliveries in, such as "1 failed" and "2/3 succeeded". No note means no deliveries: no
 * connection took the event.
 *
 * The deliveries that succeeded are held against those that were to be sent. A filtered one
 * was not: its connection did not want the event. The API counts deliveries, so one that
 * failed and was sent again counts twice, once as failed and once as what came of the retry.
 */
export function deliveryNotes(counts: DeliveryCounts): DeliveryNote[] {
  const toSend = counts.total - counts.filtered
  return DELIVERY_STATES.filter((state) => counted[state](counts) > 0).map((state) => {
    const count = counted[state](counts)
    const words = STATE_LABELS[state].toLowerCase()
    return {
      state,
      text: state === "SUCCEEDED" ? `${count}/${toSend} ${words}` : `${count} ${words}`,
    }
  })
}
