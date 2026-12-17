import type { components } from "../api/schema"

/** What the API answers to the question who is signed in. */
export type Session = components["schemas"]["SessionView"]
export type User = components["schemas"]["UserView"]

/** The page that creates the admin account, while an instance has none. */
export const SETUP_PATH = "/setup"
/** The sign-in page. */
export const SIGN_IN_PATH = "/login"
/** The page that a visitor starts at. */
export const HOME_PATH = "/events"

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
