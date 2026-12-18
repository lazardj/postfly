import { cookieIn } from "./cookies"

/**
 * The cookie in which the sidebar keeps whether it is open. The sidebar of the UI package
 * writes it, with `true` or `false`, whenever it is opened or closed.
 */
export const SIDEBAR_COOKIE = "sidebar_state"

/**
 * Whether the sidebar is open, by the cookies of the page. It is open until somebody closed it.
 *
 * The app is a static export, so no server reads this cookie for the first picture of a page.
 * The page reads it itself, once it runs in the browser.
 */
export function sidebarOpenIn(cookies: string): boolean {
  return cookieIn(cookies, SIDEBAR_COOKIE) !== "false"
}
