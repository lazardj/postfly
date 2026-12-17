/**
 * The value of a cookie in what `document.cookie` gives, or `undefined` if it is not there. The
 * value is not decoded: who compares it with what the server set wants it as it came.
 */
export function cookieIn(cookies: string, name: string): string | undefined {
  for (const pair of cookies.split(";")) {
    const equals = pair.indexOf("=")
    if (equals >= 0 && pair.slice(0, equals).trim() === name) {
      return pair.slice(equals + 1).trim()
    }
  }
  return undefined
}

/** The cookies of this page, as the browser holds them now. */
export function pageCookies(): string {
  // No page, no cookies: while Next.js renders the static pages, for example.
  return typeof document === "undefined" ? "" : document.cookie
}
