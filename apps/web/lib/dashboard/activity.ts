import type { components, operations } from "../api/schema"
import type { TimeOptions } from "../format"

export type Activity = components["schemas"]["Activity"]
type Part = components["schemas"]["Part"]

/** A period that the dashboard counts the activity of, as the API names it. */
export type Period = NonNullable<
  NonNullable<operations["getActivity"]["parameters"]["query"]>["period"]
>

/**
 * The periods that the dashboard offers, the one that it starts with first, what the page calls
 * them, and how they are cut into parts.
 */
export const PERIODS = [
  { value: "24h", label: "Last 24 hours", parts: "by the hour" },
  { value: "7d", label: "Last 7 days", parts: "in parts of 6 hours" },
  { value: "30d", label: "Last 30 days", parts: "by the day" },
] as const satisfies readonly { value: Period; label: string; parts: string }[]

/** The period of an address that names none. */
export const DEFAULT_PERIOD: Period = PERIODS[0].value

/** How often the dashboard asks for the activity again: every 30 seconds. */
export const ACTIVITY_REFRESH = 30_000

/** The period of a name, or the first one for a name that the page does not know. */
export function asPeriod(name: string | null): Period {
  return PERIODS.find((period) => period.value === name)?.value ?? DEFAULT_PERIOD
}

/**
 * The period that an address names: `?period=7d`. One that the page does not know is the
 * period of an address that names none, as the events take a range that they do not know.
 */
export function periodIn(params: Pick<URLSearchParams, "get">): Period {
  return asPeriod(params.get("period"))
}

/** The query string that names a period, with its question mark, or nothing for the first. */
export function searchOfPeriod(period: Period): string {
  return period === DEFAULT_PERIOD ? "" : `?${new URLSearchParams({ period }).toString()}`
}

/** What the page says about a period, such as "Last 24 hours". */
export function periodLabel(period: Period): string {
  return PERIODS.find((known) => known.value === period)?.label ?? period
}

/** How a period is cut into parts, in words, such as "by the hour". */
export function partsOf(period: Period): string {
  return PERIODS.find((known) => known.value === period)?.parts ?? ""
}

/** A bar of the chart of the webhooks: a part of the period, and how many arrived in it. */
export interface WebhookBar {
  start: string
  end: string
  webhooks: number
}

const webhooksIn = (part: Part) => part.events.reduce((sum, source) => sum + source.count, 0)

/** The bars of the chart of the webhooks, the earliest part first. */
export function webhookBars(activity: Activity): WebhookBar[] {
  return activity.parts.map((part) => ({
    start: part.start,
    end: part.end,
    webhooks: webhooksIn(part),
  }))
}

/** How many webhooks arrived in the whole period. */
export function totalWebhooks(activity: Activity): number {
  return activity.parts.reduce((sum, part) => sum + webhooksIn(part), 0)
}

/** How many webhooks a source received in the whole period. */
export interface SourceTotal {
  sourceId: string
  count: number
}

/**
 * How many webhooks each source received in the whole period, the source with the most first,
 * and of two with as many the one whose id comes first, as the API orders them in a part. A
 * source that received none is not there.
 */
export function webhooksBySource(activity: Activity): SourceTotal[] {
  const totals = new Map<string, number>()
  for (const part of activity.parts) {
    for (const { sourceId, count } of part.events) {
      totals.set(sourceId, (totals.get(sourceId) ?? 0) + count)
    }
  }
  return [...totals]
    .map(([sourceId, count]) => ({ sourceId, count }))
    .sort((a, b) => b.count - a.count || (a.sourceId < b.sourceId ? -1 : 1))
}

/**
 * The first sources of a list, and what the others come to: how many there are and how many
 * webhooks they received together.
 */
export function firstOf(
  totals: SourceTotal[],
  shown: number
): { first: SourceTotal[]; others: { sources: number; count: number } } {
  const rest = totals.slice(shown)
  return {
    first: totals.slice(0, shown),
    others: {
      sources: rest.length,
      count: rest.reduce((sum, source) => sum + source.count, 0),
    },
  }
}

type Attempts = components["schemas"]["Attempts"]

/** What an attempt came to, as the API counts the attempts. */
export type Result = keyof Attempts

/**
 * What an attempt can come to, in the order in which the chart stacks them from below: what
 * succeeded first, what got no answer at all last.
 */
export const RESULTS = [
  { key: "succeeded", label: "Succeeded", caption: "The destination answered with 2xx." },
  {
    key: "otherStatus",
    label: "Another status",
    caption: "The destination answered with another status.",
  },
  {
    key: "noAnswer",
    label: "No answer",
    caption: "A timeout, a refused connection, or an address that Postfly does not send to.",
  },
] as const satisfies readonly { key: Result; label: string; caption: string }[]

/** A bar of the chart of the attempts: a part of the period, and what its attempts came to. */
export interface AttemptBar extends Attempts {
  start: string
  end: string
}

/** The bars of the chart of the attempts, the earliest part first. */
export function attemptBars(activity: Activity): AttemptBar[] {
  return activity.parts.map((part) => ({ start: part.start, end: part.end, ...part.attempts }))
}

const attemptsIn = (attempts: Attempts) =>
  attempts.succeeded + attempts.otherStatus + attempts.noAnswer

/** What the attempts of the whole period came to, and how many there were. */
export function totalAttempts(activity: Activity): Attempts & { all: number } {
  const total = { succeeded: 0, otherStatus: 0, noAnswer: 0 }
  for (const { attempts } of activity.parts) {
    total.succeeded += attempts.succeeded
    total.otherStatus += attempts.otherStatus
    total.noAnswer += attempts.noAnswer
  }
  return { ...total, all: attemptsIn(total) }
}

/**
 * The result that is at the top of the bar of a part, which has the round corners: the last
 * one of `RESULTS` that the part has attempts of. `undefined` for a part without any.
 */
export function topOf(attempts: Attempts): Result | undefined {
  return [...RESULTS].reverse().find((result) => attempts[result.key] > 0)?.key
}

/**
 * How many of the attempts succeeded, in percent with one place after the point, or `null`
 * when there were none. It says 100% only when every one succeeded, and 0% only when none
 * did: 1 failure in 10,000 is 99.9%, not 100.0%.
 */
export function successRate(attempts: Attempts): string | null {
  const all = attemptsIn(attempts)
  if (all === 0) {
    return null
  }
  if (attempts.succeeded === all || attempts.succeeded === 0) {
    return attempts.succeeded === 0 ? "0%" : "100%"
  }
  const tenths = Math.min(999, Math.max(1, Math.round((attempts.succeeded / all) * 1000)))
  return `${(tenths / 10).toFixed(1)}%`
}

/**
 * The time zone of the browser, which the API cuts the period by: its hours and its days. UTC
 * where the browser does not say.
 */
export function browserTimeZone(): string {
  return Intl.DateTimeFormat().resolvedOptions().timeZone || "UTC"
}

/**
 * What the chart writes under the bar of a part, in the time zone that the API cut the period
 * by: the hour that it begins at for the hours, and its day for 6 hours and for the days.
 */
export function partLabel(start: string, period: Period, options: TimeOptions = {}): string {
  const { locale, timeZone } = options
  return new Intl.DateTimeFormat(
    locale,
    period === "24h"
      ? { hour: "2-digit", minute: "2-digit", hourCycle: "h23", timeZone }
      : { month: "short", day: "numeric", timeZone }
  ).format(new Date(start))
}

/**
 * The parts that begin a day, in the time zone that the API cut the period by: those whose
 * day is not the day of the part before. The chart of 7 days writes its days under them, and
 * nothing under the others. The first part is not among them: what came before it is unknown.
 */
export function dayStarts(parts: { start: string }[], timeZone?: string): string[] {
  const dayOf = new Intl.DateTimeFormat("en-US", { dateStyle: "short", timeZone })
  return parts
    .filter(
      (part, index) =>
        index > 0 &&
        dayOf.format(new Date(part.start)) !== dayOf.format(new Date(parts[index - 1]!.start))
    )
    .map((part) => part.start)
}

/**
 * The whole of a part, for its tooltip and its row of the table: `Mar 1, 14:00 – 15:00` for an
 * hour or 6 hours, `Sun, Mar 1` for a day.
 */
export function partSpan(
  part: { start: string; end: string },
  period: Period,
  options: TimeOptions = {}
): string {
  const { locale, timeZone } = options
  if (period === "30d") {
    return new Intl.DateTimeFormat(locale, {
      weekday: "short",
      month: "short",
      day: "numeric",
      timeZone,
    }).format(new Date(part.start))
  }
  return new Intl.DateTimeFormat(locale, {
    month: "short",
    day: "numeric",
    hour: "2-digit",
    minute: "2-digit",
    hourCycle: "h23",
    timeZone,
  }).formatRange(new Date(part.start), new Date(part.end))
}
