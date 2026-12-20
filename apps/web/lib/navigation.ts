import {
  InboxIcon,
  LayoutDashboardIcon,
  type LucideIcon,
  SendIcon,
  SettingsIcon,
  TriangleAlertIcon,
  WaypointsIcon,
  WebhookIcon,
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
  // The page that a visitor starts at, `HOME_PATH`.
  { title: "Dashboard", href: "/dashboard", icon: LayoutDashboardIcon },
  { title: "Events", href: "/events", icon: InboxIcon },
  { title: "Failed deliveries", href: "/failed-deliveries", icon: TriangleAlertIcon },
  // A source is where the webhooks of a sender arrive, so it has the sign of a webhook.
  { title: "Sources", href: "/sources", icon: WebhookIcon },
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
export const DOCS_URL = "https://github.com/postflyhq/postfly/tree/main/docs"

/** Where the guides say how to set the address that the URL of every source starts with. */
export const PUBLIC_URL_GUIDE = `${DOCS_URL}/configuration.md#the-public-url`

/** Where the guides say how a destination checks that a request comes from Postfly. */
export const SIGNING_GUIDE = `${DOCS_URL}/deliveries.md#checking-that-a-request-comes-from-postfly`

/** Where the guides say which headers a destination can have, and how they are sent. */
export const HEADERS_GUIDE = `${DOCS_URL}/deliveries.md#2-the-headers-of-the-destination`

/** Where the guides say what a test request to a destination is. */
export const TEST_REQUEST_GUIDE = `${DOCS_URL}/deliveries.md#a-test-request`

/** Where the guides say what the filter rules of a connection are, and how they compare. */
export const FILTERS_GUIDE = `${DOCS_URL}/filters.md#operators`

/** Where the guides say what the retry policy of a connection is. */
export const RETRY_POLICY_GUIDE = `${DOCS_URL}/retries.md#the-retry-policy`

/** The guide to a retry of a failed delivery, and to a replay. */
export const RETRY_GUIDE = `${DOCS_URL}/deliveries.md#sending-again`

/** Where the guides say what an API key is, and what it can do. */
export const API_KEY_GUIDE = `${DOCS_URL}/api.md#an-api-key`

/** Where the guides say how long Postfly keeps an event, and how to change it. */
export const OLD_EVENTS_GUIDE = `${DOCS_URL}/configuration.md#old-events`

/** The guides that the pages link to, for a test to look for their headings. */
export const GUIDES = [
  PUBLIC_URL_GUIDE,
  SIGNING_GUIDE,
  HEADERS_GUIDE,
  TEST_REQUEST_GUIDE,
  FILTERS_GUIDE,
  RETRY_POLICY_GUIDE,
  RETRY_GUIDE,
  API_KEY_GUIDE,
  OLD_EVENTS_GUIDE,
]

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

/** The page that creates a destination. */
export const NEW_DESTINATION_PATH = "/destinations/new"

/** The page of one destination. */
const DESTINATION_PATH = "/destinations/view"

/** The address of the page of a destination. */
export function destinationPath(destinationId: string): string {
  return `${DESTINATION_PATH}?id=${encodeURIComponent(destinationId)}`
}

/** The list of connections. */
const CONNECTIONS_PATH = "/connections"

/** The page that creates a connection. */
export const NEW_CONNECTION_PATH = "/connections/new"

/** The page of one connection. */
const CONNECTION_PATH = "/connections/view"

/** The address of the page of a connection. */
export function connectionPath(connectionId: string): string {
  return `${CONNECTION_PATH}?id=${encodeURIComponent(connectionId)}`
}

/** The ends of a connection, or of the connections that a list is narrowed to. */
export type Ends = { source?: string; destination?: string }

/** A query string with the ends that are there, as the list and the new form read them. */
function endsQuery({ source, destination }: Ends): string {
  const params = new URLSearchParams()
  if (source !== undefined) {
    params.set("source", source)
  }
  if (destination !== undefined) {
    params.set("destination", destination)
  }
  const query = params.toString()
  return query ? `?${query}` : ""
}

/** The address of the list of connections, narrowed to those of a source or a destination. */
export function connectionsPath(ends: Ends = {}): string {
  return `${CONNECTIONS_PATH}${endsQuery(ends)}`
}

/** The address of the form of a new connection, which starts with the ends that it names. */
export function newConnectionPath(ends: Ends = {}): string {
  return `${NEW_CONNECTION_PATH}${endsQuery(ends)}`
}

/** A thing with a name, which the API says for its id. A connection may have none. */
export type Named = { kind: "source" | "destination" | "connection"; id: string }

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
  [NEW_DESTINATION_PATH]: () => ({ title: "New destination" }),
  [DESTINATION_PATH]: (params) => {
    const id = params.get("id") ?? ""
    return id
      ? { title: shortId(id), named: { kind: "destination", id } }
      : { title: "Destination" }
  },
  [NEW_CONNECTION_PATH]: () => ({ title: "New connection" }),
  [CONNECTION_PATH]: (params) => {
    const id = params.get("id") ?? ""
    return id ? { title: shortId(id), named: { kind: "connection", id } } : { title: "Connection" }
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
