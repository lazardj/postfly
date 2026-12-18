/** A minute, in milliseconds. */
export const MINUTE = 60_000

/** The start of the minute that a moment is in. */
export function minuteOf(time: number): number {
  return Math.floor(time / MINUTE) * MINUTE
}

/** How long it is from a moment to the start of the next minute, in milliseconds. */
export function untilNextMinute(time: number): number {
  return minuteOf(time) + MINUTE - time
}
