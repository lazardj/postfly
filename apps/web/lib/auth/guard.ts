import type { components } from "../api/schema"

/** What the API answers to the question who is signed in. */
export type Session = components["schemas"]["SessionView"]
export type User = components["schemas"]["UserView"]

/** The page that creates the admin account, while an instance has none. */
export const SETUP_PATH = "/setup"
/** The sign-in page. */
export const SIGN_IN_PATH = "/login"
/** The page that a visitor starts at: the dashboard. */
export const HOME_PATH = "/dashboard"

/** What the backend answers itself. No page of the app is at these paths or below them. */
const NOT_A_PAGE = /^\/(api|in|actuator)(\/|$)/

/** The pages that a sign-in does not lead back to: it would start over there. */
const BEFORE_THE_SIGN_IN = /^\/(login|setup)\/?$/

/** An address to read a path against. Nothing is ever sent to it. */
const SOMEWHERE = "http://postfly.invalid"

/** A backslash, which a browser reads as a slash, or a character that cannot be seen. */
const isTricky = (character: string) =>
  character === "\\" || character < " " || character === "\u007f"

/**
 * The page to go to after a sign-in: what the address of the sign-in page names as `next`, if
 * that is a page of this app, and the dashboard otherwise.
 *
 * Anyone can write the `next` of a link to the sign-in page. A link that led on to another
 * site after the sign-in would lend that site the trust in this one, so nothing but a path of
 * this app gets through: not `https://evil.test`, not `//evil.test`, and not a path
 * that a browser reads as one of those.
 */
export function safeNext(next: string | null | undefined): string {
  // One slash, and no second one after it: two start the name of another site.
  if (!next || !next.startsWith("/") || next.startsWith("//") || [...next].some(isTricky)) {
    return HOME_PATH
  }
  let url: URL
  try {
    url = new URL(next, SOMEWHERE)
  } catch {
    return HOME_PATH
  }
  // What is gone to is the path as it was read, not as it was written. `/.//evil.test`
  // is `//evil.test` once it is read, so the two slashes are looked for again.
  const path = url.pathname + url.search + url.hash
  if (
    url.origin !== SOMEWHERE ||
    path.startsWith("//") ||
    NOT_A_PAGE.test(url.pathname) ||
    BEFORE_THE_SIGN_IN.test(url.pathname)
  ) {
    return HOME_PATH
  }
  return path
}

/**
 * The sign-in page with the place to come back to: `/login?next=/events`.
 *
 * @param next a path of the app, with its query string and its fragment
 */
export function signInPath(next: string): string {
  // A slash may stand in a query string as it is, and the address stays readable with it.
  return `${SIGN_IN_PATH}?next=${encodeURIComponent(next).replaceAll("%2F", "/")}`
}

/**
 * Where a page for the signed-in admin sends a visitor instead, or `null` if they may stay:
 * to the setup while the instance has no admin, to the sign-in page if nobody is signed in.
 *
 * This is for the visitor and protects nothing. The pages are files that anyone can load, and
 * what they show comes from the API, which lets nobody in without a sign-in.
 *
 * @param current the path that the visitor is at, with its query string and its fragment
 */
export function redirectFor(session: Session, current: string): string | null {
  if (session.setupRequired) {
    return SETUP_PATH
  }
  if (session.user === null) {
    return signInPath(current)
  }
  return null
}

/**
 * Where the sign-in page sends a visitor instead, or `null` if they may stay: to the setup
 * while the instance has no admin, and on to where they were going if they are signed in.
 *
 * @param next what the address of the sign-in page names as `next`
 */
export function signInRedirect(session: Session, next: string | null): string | null {
  if (session.setupRequired) {
    return SETUP_PATH
  }
  if (session.user !== null) {
    return safeNext(next)
  }
  return null
}

/**
 * Where the setup page sends a visitor instead, or `null` if they may stay. The setup is there
 * only while the instance has no admin. After that it leads to the sign-in page, which sends
 * the admin on if they are signed in.
 */
export function setupRedirect(session: Session): string | null {
  return session.setupRequired ? null : SIGN_IN_PATH
}
