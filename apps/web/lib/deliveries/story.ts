import type { components } from "../api/schema"

export type Delivery = components["schemas"]["DeliveryView"]
export type DeliveryOrigin = components["schemas"]["DeliveryOrigin"]

/** The states of a delivery that is not at an end: something happens to it by itself. */
const UNDER_WAY: ReadonlySet<string> = new Set(["PENDING", "IN_FLIGHT", "RETRYING"])

/** Whether a delivery is not at an end yet. */
export function isUnderWay(delivery: Pick<Delivery, "state">): boolean {
  return UNDER_WAY.has(delivery.state)
}

/** A delivery of an event, with its place among the others. */
export interface DeliveryStep {
  delivery: Delivery
  /** Its number among the deliveries of the event: 1 for the oldest. */
  number: number
  /** The number of the delivery that it repeats, or `null` if it repeats none of them. */
  repeats: number | null
  /** The number of the delivery that repeats it, the latest if there are several, or `null`. */
  repeatedBy: number | null
}

/**
 * The deliveries of an event as a story: each with a number to call it by, and with the
 * numbers of what it repeats and of what repeats it.
 *
 * @param deliveries as the API has them, the oldest first
 */
export function storyOf(deliveries: readonly Delivery[]): DeliveryStep[] {
  const numberOf = new Map(deliveries.map((delivery, index) => [delivery.id, index + 1]))
  const repeatedBy = new Map<string, number>()
  deliveries.forEach((delivery, index) => {
    if (delivery.replayOf) {
      // The later one stays: the oldest comes first.
      repeatedBy.set(delivery.replayOf, index + 1)
    }
  })
  return deliveries.map((delivery, index) => ({
    delivery,
    number: index + 1,
    repeats: (delivery.replayOf && numberOf.get(delivery.replayOf)) || null,
    repeatedBy: repeatedBy.get(delivery.id) ?? null,
  }))
}

/**
 * Whether a delivery can be retried: it failed, and nothing repeats it. The API retries a
 * failed delivery once. If its retry failed too, that one is the one to retry.
 */
export function canRetry(step: DeliveryStep): boolean {
  return step.delivery.state === "FAILED" && step.repeatedBy === null
}

const ORIGINS: Record<DeliveryOrigin, string | null> = {
  ingest: null,
  replay: "Replay",
  manual_retry: "Retry",
}

/**
 * What a delivery is besides the first one through its connection: "Replay of #1", "Retry of
 * #2", or nothing for a delivery that the arriving event got.
 */
export function originNote(step: DeliveryStep): string | null {
  const origin = ORIGINS[step.delivery.origin]
  if (origin === null || origin === undefined) {
    return null
  }
  return step.repeats === null ? origin : `${origin} of #${step.repeats}`
}

/**
 * What went wrong with a delivery that none of its attempts says: an attempt that was cut off
 * leaves its words at the delivery only.
 */
export function loneError(delivery: Delivery): string | null {
  if (!delivery.lastError) {
    return null
  }
  return delivery.attempts.at(-1)?.error === delivery.lastError ? null : delivery.lastError
}

const many = (count: number, one: string, several: string) =>
  `${count} ${count === 1 ? one : several}`

/**
 * What to say after a replay, about the deliveries that it stored: how many are on their way,
 * and how many the filter rules kept out.
 */
export function replayNote(stored: readonly Pick<Delivery, "state">[]): string {
  const filtered = stored.filter((delivery) => delivery.state === "FILTERED").length
  const queued = stored.length - filtered
  const keep = many(filtered, "connection keeps", "connections keep")
  const kept = filtered === 0 ? "" : ` ${keep} the event out with filter rules.`
  return queued === 0
    ? `Nothing is sent.${kept}`
    : `${many(queued, "delivery is", "deliveries are")} on the way.${kept}`
}
