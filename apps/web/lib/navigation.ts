import {
  ArrowDownToLineIcon,
  InboxIcon,
  type LucideIcon,
  SendIcon,
  SettingsIcon,
  TriangleAlertIcon,
  WaypointsIcon,
} from "lucide-react"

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

/**
 * Whether a visitor at `pathname` is at the page of `href` or at a page below it. A page that
 * a server answered with a slash at its end, `/events/`, counts as the page.
 */
export function isActive(href: string, pathname: string): boolean {
  return pathname === href || pathname.startsWith(`${href}/`)
}

/** A step of the breadcrumbs. The last one is where the visitor is, and has no link. */
export type Crumb = { title: string; href?: string }

/** The breadcrumbs of a path: the page of the sidebar that it belongs to. */
export function breadcrumbs(pathname: string): Crumb[] {
  const item = [...MAIN_NAV, SETTINGS_NAV].find((item) => isActive(item.href, pathname))
  return item ? [{ title: item.title }] : []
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
