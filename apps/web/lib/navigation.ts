import {
  ArrowDownToLineIcon,
  InboxIcon,
  type LucideIcon,
  SendIcon,
  SettingsIcon,
  TriangleAlertIcon,
  WaypointsIcon,
} from "lucide-react"

import { shortId } from "./format"

/** A page that the sidebar leads to. */
export type NavItem = {
  title: string
  /** The path of the page. The pages below it belong to it: `/events/view` to `/events`. */
  href: string
  icon: LucideIcon
}

/** The pages of the sidebar, in its order. */
export const MAIN_NAV: readonly NavItem[] = [
  { title: "Events", href: "/events", icon: InboxIcon },
  { title: "Failed deliveries", href: "/failed-deliveries", icon: TriangleAlertIcon },
  { title: "Sources", href: "/sources", icon: ArrowDownToLineIcon },
  { title: "Destinations", href: "/destinations", icon: SendIcon },
  { title: "Connections", href: "/connections", icon: WaypointsIcon },
]

/** The page that the sidebar keeps apart, at its lower end. */
export const SETTINGS_NAV: NavItem = { title: "Settings", href: "/settings", icon: SettingsIcon }

/** The page whose item shows how many deliveries failed. */
export const FAILED_DELIVERIES_PATH = "/failed-deliveries"

/** Where the user menu leads to for the API keys. */
export const API_KEYS_PATH = "/settings#api-keys"

/**
 * The guides. They are in the repository until the website has them.
 */
export const DOCS_URL = "https://github.com/lazardj/postfly/tree/main/docs"

/** Where the guides say how to set the address that the URL of every source starts with. */
export const PUBLIC_URL_GUIDE = `${DOCS_URL}/configuration.md#the-public-url`

/**
 * Whether a visitor at `pathname` is at the page of `href` or at a page below it. A page that
 * a server answered with a slash at its end, `/events/`, counts as the page.
 */
export function isActive(href: string, pathname: string): boolean {
  return pathname === href || pathname.startsWith(`${href}/`)
}

/** The page of one event. Its address names the event: the app has no page for each id. */
const EVENT_PATH = "/events/view"

/** The address of the page of an event. */
export function eventPath(eventId: string): string {
  return `${EVENT_PATH}?id=${encodeURIComponent(eventId)}`
}

/** The page that creates a source. */
export const NEW_SOURCE_PATH = "/sources/new"

/** The page of one source, which names it as the page of an event names its event. */
const SOURCE_PATH = "/sources/view"

/** The address of the page of a source. */
export function sourcePath(sourceId: string): string {
  return `${SOURCE_PATH}?id=${encodeURIComponent(sourceId)}`
}

/** A thing with a name, which the API says for its id. */
export type Named = { kind: "source"; id: string }

/**
 * A step of the breadcrumbs. The last one is where the visitor is, and has no link.
 *
 * A step that stands for a thing with a name says so (`named`). Its title is what the address
 * has, a short id, and stands there until the API has said the name.
 */
export type Crumb = { title: string; href?: string; named?: Named }

/**
 * The pages below a page of the sidebar, each with its step of the breadcrumbs: the thing that
 * its address names.
 */
const BELOW: Record<string, (params: URLSearchParams) => Crumb> = {
  [EVENT_PATH]: (params) => ({ title: shortId(params.get("id") ?? "") || "Event" }),
  [NEW_SOURCE_PATH]: () => ({ title: "New source" }),
  [SOURCE_PATH]: (params) => {
    const id = params.get("id") ?? ""
    return id ? { title: shortId(id), named: { kind: "source", id } } : { title: "Source" }
  },
}

/**
 * The breadcrumbs of an address: the page of the sidebar that it belongs to, and after it the
 * page below that one, if the visitor is there.
 *
 * @param search the query string of the address, which names what a page below shows
 */
export function breadcrumbs(pathname: string, search = ""): Crumb[] {
  const item = [...MAIN_NAV, SETTINGS_NAV].find((item) => isActive(item.href, pathname))
  if (!item) {
    return []
  }
  const below = BELOW[pathname.endsWith("/") ? pathname.slice(0, -1) : pathname]
  return below
    ? [{ title: item.title, href: item.href }, below(new URLSearchParams(search))]
    : [{ title: item.title }]
}

/** The most deliveries that the sidebar counts out. */
const COUNTED = 999

/** How the sidebar writes a number of failed deliveries, or `null` for none. */
export function countLabel(count: number | undefined): string | null {
  if (count === undefined || count <= 0) {
    return null
  }
  return count > COUNTED ? `${COUNTED}+` : String(count)
}
