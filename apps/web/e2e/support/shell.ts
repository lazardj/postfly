import { expect, type Locator, type Page } from "@playwright/test"

/** The pages of the sidebar: what the item says, and the path that it leads to. */
export const PAGES = [
  { title: "Dashboard", path: "/dashboard" },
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

/**
 * Waits until something that opens with a movement, such as a menu, is there and has stopped
 * moving. A test clicks into it only after that.
 *
 * Playwright brings what it clicks into view first. For something that still moves it does
 * that by scrolling the page, which a long page lets it do even while an open menu holds the
 * page still for everybody else. The menu then moves away from under the pointer and closes.
 */
export async function atRest(opened: Locator) {
  await expect(opened).toBeVisible()
  await opened.evaluate(async (element) => {
    const moving = element.getAnimations({ subtree: true })
    await Promise.all(moving.map((animation) => animation.finished.catch(() => undefined)))
  })
}

/**
 * Chooses one of the things that a field offers. One list at a time: the list of the choice
 * before closes with a movement, and is there for a moment with the next one.
 */
export async function chooseFrom(page: Page, select: Locator, option: string) {
  const options = page.getByRole("listbox")
  await expect(options).toHaveCount(0)
  await select.click()
  await atRest(options)
  await options.getByRole("option", { name: option, exact: true }).click()
  await expect(options).toHaveCount(0)
}
