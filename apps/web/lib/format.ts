/** The start and the end of an id, which tell two events of the same moment apart. */
export function shortId(id: string): string {
  return id.length <= 13 ? id : `${id.slice(0, 8)}…${id.slice(-4)}`
}

const UNITS = ["kB", "MB", "GB"]

/** A number of bytes as people read it: `0 B`, `512 B`, `1.5 kB`, `12 kB`, `1.0 MB`. */
export function formatBytes(bytes: number): string {
  if (bytes < 1000) {
    return `${bytes} B`
  }
  let value = bytes
  let unit = -1
  do {
    value /= 1000
    unit += 1
  } while (value >= 999.5 && unit < UNITS.length - 1)
  // One digit after the point for a small number, none for a large one.
  return `${value < 9.95 ? value.toFixed(1) : Math.round(value)} ${UNITS[unit]}`
}

/** Where and for whom a time is written. Both are the browser's own unless a test says so. */
export interface TimeOptions {
  locale?: string
  timeZone?: string
}

/**
 * A moment as a short text with its seconds, such as `Dec 17, 18:42:07`, in the time of the
 * place where the browser is. The year is on the screen only for a moment of another year.
 *
 * @param now the current time, to know the current year by
 */
export function formatTime(iso: string, now: number, options: TimeOptions = {}): string {
  const time = new Date(iso)
  if (Number.isNaN(time.getTime())) {
    return iso
  }
  const yearOf = (date: Date) =>
    new Intl.DateTimeFormat("en", { year: "numeric", timeZone: options.timeZone }).format(date)
  return new Intl.DateTimeFormat(options.locale, {
    year: yearOf(time) === yearOf(new Date(now)) ? undefined : "numeric",
    month: "short",
    day: "numeric",
    hour: "2-digit",
    minute: "2-digit",
    second: "2-digit",
    hourCycle: "h23",
    timeZone: options.timeZone,
  }).format(time)
}

/** How long something took, as people read it: `132 ms`, `1.2 s`, `60 s`. */
export function formatDuration(milliseconds: number): string {
  const whole = Math.round(milliseconds)
  if (whole < 1000) {
    return `${whole} ms`
  }
  const seconds = whole / 1000
  return `${seconds < 9.95 ? seconds.toFixed(1) : Math.round(seconds)} s`
}

/** A number of whole days, as people read it: `1 day`, `90 days`. */
export function formatDays(days: number): string {
  return days === 1 ? "1 day" : `${days} days`
}
