import type { Page } from "@playwright/test"

/** The pages of the sidebar: what the item says, and the path that it leads to. */
export const PAGES = [
  { title: "Events", path: "/events" },
  { title: "Failed deliveries", path: "/failed-deliveries" },
  { title: "Sources", path: "/sources" },
  { title: "Destinations", path: "/destinations" },
  { title: "Connections", path: "/connections" },
  { title: "Settings", path: "/settings" },
]

/** The parts of the frame of the app, as a test finds them. */
export function shell(page: Page) {
  const sidebar = page.locator('[data-slot="sidebar"]')
  const pages = page.getByRole("navigation", { name: "Main" })
  return {
    /** The sidebar of a wide window. `data-state` says whether it is expanded or collapsed. */
    sidebar,
    pages,
    item: (title: string) => pages.getByRole("link", { name: title, exact: true }),
    current: pages.locator('[aria-current="page"]'),
    logo: page.locator('img[src^="/brand/postfly-logo-"]:visible'),
    mark: page.locator('img[src="/brand/postfly-mark.svg"]:visible'),
    trigger: page.locator('[data-slot="sidebar-trigger"]'),
    tooltip: page.locator('[data-slot="tooltip-content"]'),
    breadcrumbs: page.getByRole("navigation", { name: "breadcrumb" }),
    heading: page.getByRole("heading", { level: 1 }),
    loading: page.getByRole("status", { name: "Loading" }),
    userButton: page.locator('[data-slot="sidebar-footer"]').getByRole("button"),
    /** The user menu, and the menu that its item "Theme" opens next to it. */
    menu: page.locator('[data-slot="dropdown-menu-content"]'),
    themes: page.locator('[data-slot="dropdown-menu-sub-content"]'),
    failedCount: page.locator('[data-slot="sidebar-menu-badge"]'),
  }
}
