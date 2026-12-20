import { createServer } from "node:net"

import { expect, type Locator, type Page, test } from "@playwright/test"

import { ADMIN, ADMIN_INITIALS, send, signIn } from "./support/admin"
import { atRest, PAGES, shell } from "./support/shell"

const DOCS = "https://github.com/postflyhq/postfly/tree/main/docs"

/** A port of this machine that nothing listens on: it was free a moment ago. */
async function closedPort(): Promise<number> {
  const server = createServer()
  await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve))
  const address = server.address()
  await new Promise((resolve) => server.close(resolve))
  if (address === null || typeof address === "string") {
    throw new Error("The server has no port.")
  }
  return address.port
}

async function openUserMenu(page: Page) {
  const { userButton, menu } = shell(page)
  await userButton.click()
  await atRest(menu)
  return menu
}

async function closeUserMenu(page: Page) {
  const { menu, themes } = shell(page)
  await expect(async () => {
    await page.keyboard.press("Escape")
    await expect(menu).toBeHidden({ timeout: 500 })
    await expect(themes).toBeHidden({ timeout: 500 })
  }).toPass()
}

test.beforeEach(async ({ page }) => {
  await signIn(page)
})

test.describe("the sidebar", () => {
  test("has the pages of Postfly, in their order, and the settings apart", async ({ page }) => {
    await page.goto("/events")
    const { pages } = shell(page)

    await expect(pages.getByRole("link")).toHaveText(PAGES.map((page) => page.title))
    // The settings are in a group of their own, the last one.
    const groups = pages.locator('[data-slot="sidebar-group"]')
    await expect(groups).toHaveCount(2)
    await expect(groups.last().getByRole("link")).toHaveText(["Settings"])
    // And at the lower end of the sidebar, away from the others and next to the user.
    const top = async (locator: Locator) => (await locator.boundingBox())?.y ?? 0
    const settings = await top(shell(page).item("Settings"))
    expect(settings - (await top(shell(page).item("Connections")))).toBeGreaterThan(200)
    expect((await top(shell(page).userButton)) - settings).toBeLessThan(80)
  })

  for (const { title, path } of PAGES) {
    test(`leads to ${path} and marks it`, async ({ page }) => {
      await page.goto(path === "/events" ? "/settings" : "/events")
      const { item, current, heading, breadcrumbs } = shell(page)

      await item(title).click()

      await expect(page).toHaveURL(new RegExp(`${path}$`))
      await expect(heading).toHaveText(title)
      await expect(page).toHaveTitle(`${title} · Postfly`)
      await expect(current).toHaveText([title])
      await expect(item(title)).toHaveAttribute("data-active", "")
      await expect(breadcrumbs.getByRole("listitem")).toHaveText([title])
      await expect(breadcrumbs.locator('[aria-current="page"]')).toHaveText(title)
    })
  }

  test("marks the page that was opened by its address", async ({ page }) => {
    await page.goto("/connections")

    await expect(shell(page).current).toHaveText(["Connections"])
  })

  test("marks the page under an address with a slash at its end", async ({ page }) => {
    await page.goto("/destinations/")

    await expect(shell(page).current).toHaveText(["Destinations"])
    await expect(shell(page).heading).toHaveText("Destinations")
  })

  test("shows the logo, and it leads to the dashboard", async ({ page }) => {
    await page.goto("/settings")
    const { sidebar, logo, mark } = shell(page)

    await expect(sidebar).toHaveAttribute("data-state", "expanded")
    await expect(logo).toHaveCount(1)
    await expect(mark).toHaveCount(0)

    await sidebar.getByRole("link", { name: "Postfly" }).click()

    await expect(page).toHaveURL(/\/dashboard$/)
  })

  test("gets no background under the pointer, unlike the items of the pages", async ({ page }) => {
    await page.goto("/settings")
    const { sidebar, trigger, item } = shell(page)
    const backgroundOf = (locator: Locator) =>
      locator.evaluate((element) => getComputedStyle(element).backgroundColor)
    const none = "rgba(0, 0, 0, 0)"
    // An item gets one, so a logo without one is not a test that cannot see it.
    await expect(item("Sources")).not.toHaveAttribute("data-active")
    await item("Sources").hover()
    await expect.poll(() => backgroundOf(item("Sources"))).not.toBe(none)

    for (const state of ["expanded", "collapsed"]) {
      if (state === "collapsed") {
        await trigger.click()
      }
      await expect(sidebar).toHaveAttribute("data-state", state)
      const logo = sidebar.getByRole("link", { name: "Postfly" })

      await logo.hover()
      expect(await backgroundOf(logo), state).toBe(none)
      await page.mouse.down()
      expect(await backgroundOf(logo), state).toBe(none)
      await page.mouse.move(0, 0)
      await page.mouse.up()
    }

    // Who comes with the keyboard still sees where the focus is.
    const logo = sidebar.getByRole("link", { name: "Postfly" })
    await logo.focus()
    await page.keyboard.press("Tab")
    await page.keyboard.press("Shift+Tab")
    await expect(logo).toBeFocused()
    expect(await logo.evaluate((element) => getComputedStyle(element).boxShadow)).not.toBe("none")
  })

  test("shows the logo for the theme", async ({ page }) => {
    await page.emulateMedia({ colorScheme: "light" })
    await page.goto("/events")
    await expect(shell(page).logo).toHaveAttribute("src", "/brand/postfly-logo-light.svg")

    await page.emulateMedia({ colorScheme: "dark" })
    await expect(shell(page).logo).toHaveAttribute("src", "/brand/postfly-logo-dark.svg")
  })

  test("collapses to icons with the button, and shows the bird alone", async ({ page }) => {
    await page.goto("/events")
    const { sidebar, trigger, logo, mark, item } = shell(page)
    const wide = (await sidebar.locator('[data-slot="sidebar-container"]').boundingBox())?.width

    await trigger.click()

    await expect(sidebar).toHaveAttribute("data-state", "collapsed")
    await expect(sidebar).toHaveAttribute("data-collapsible", "icon")
    await expect(mark).toHaveCount(1)
    await expect(logo).toHaveCount(0)
    // The items are still there, as icons.
    await expect(item("Sources")).toBeVisible()
    await expect
      .poll(
        async () => (await sidebar.locator('[data-slot="sidebar-container"]').boundingBox())?.width
      )
      .toBeLessThan((wide ?? 0) / 3)

    await trigger.click()

    await expect(sidebar).toHaveAttribute("data-state", "expanded")
    await expect(logo).toHaveCount(1)
    await expect(mark).toHaveCount(0)
  })

  test("has an edge that is no handle: no cursor of a resize, and a click does nothing", async ({
    page,
  }) => {
    await page.goto("/events")
    const { sidebar, trigger } = shell(page)
    const container = sidebar.locator('[data-slot="sidebar-container"]')

    for (const state of ["expanded", "collapsed"]) {
      if (state === "collapsed") {
        await trigger.click()
      }
      await expect(sidebar).toHaveAttribute("data-state", state)
      // Wait until it has its width, so that its edge is where it stays.
      let width = -1
      await expect
        .poll(async () => {
          const before = width
          width = (await container.boundingBox())?.width ?? 0
          return width === before
        })
        .toBe(true)
      const box = await container.boundingBox()
      const edge = (box?.x ?? 0) + (box?.width ?? 0)
      const middle = (box?.y ?? 0) + (box?.height ?? 0) / 2

      // Just inside the edge, on it, and just outside it.
      for (const x of [edge - 4, edge, edge + 4]) {
        await page.mouse.move(x, middle)
        const cursor = await page.evaluate(
          ({ x, y }) => {
            const under = document.elementFromPoint(x, y)
            return under ? getComputedStyle(under).cursor : "nothing there"
          },
          { x, y: middle }
        )
        expect(cursor, `${state}, at ${x - edge} from the edge`).not.toMatch(/resize/)

        await page.mouse.click(x, middle)
        await expect(sidebar).toHaveAttribute("data-state", state)
        await expect(page).toHaveURL(/\/events$/)
      }
    }
  })

  for (const key of ["Control+b", "Meta+b"]) {
    test(`collapses and expands with ${key}`, async ({ page }) => {
      await page.goto("/events")
      const { sidebar, heading } = shell(page)
      await expect(heading).toHaveText("Events")

      await page.keyboard.press(key)
      await expect(sidebar).toHaveAttribute("data-state", "collapsed")

      await page.keyboard.press(key)
      await expect(sidebar).toHaveAttribute("data-state", "expanded")
    })
  }

  test("names its items in tooltips when it is collapsed, and only then", async ({ page }) => {
    await page.goto("/events")
    const { trigger, item, tooltip, sidebar } = shell(page)

    await item("Destinations").hover()
    await expect(tooltip).toBeHidden()

    await trigger.click()
    await expect(sidebar).toHaveAttribute("data-state", "collapsed")
    for (const title of ["Destinations", "Failed deliveries", "Settings"]) {
      await item(title).hover()
      // The tooltip of the item before may still be on its way out.
      await expect(tooltip.filter({ hasText: title })).toBeVisible()
    }
  })

  test("is found collapsed again after the page was loaded again", async ({ page }) => {
    await page.goto("/events")
    const { trigger, sidebar, mark, heading } = shell(page)
    await trigger.click()
    await expect(sidebar).toHaveAttribute("data-state", "collapsed")

    await page.reload()

    await expect(heading).toHaveText("Events")
    await expect(sidebar).toHaveAttribute("data-state", "collapsed")
    await expect(mark).toHaveCount(1)

    await trigger.click()
    await page.reload()

    await expect(heading).toHaveText("Events")
    await expect(sidebar).toHaveAttribute("data-state", "expanded")
  })

  test("collapses in a browser that keeps no cookie of the page", async ({ page }) => {
    await page.addInitScript(() => {
      Object.defineProperty(document, "cookie", { get: () => "", set: () => {} })
    })
    await page.goto("/events")
    const { trigger, sidebar, heading } = shell(page)
    await expect(heading).toHaveText("Events")

    await trigger.click()
    await expect(sidebar).toHaveAttribute("data-state", "collapsed")

    await trigger.click()
    await expect(sidebar).toHaveAttribute("data-state", "expanded")
  })

  test("stays collapsed from page to page", async ({ page }) => {
    await page.goto("/events")
    const { trigger, sidebar, item, heading } = shell(page)
    await trigger.click()

    await item("Sources").click()

    await expect(heading).toHaveText("Sources")
    await expect(sidebar).toHaveAttribute("data-state", "collapsed")
  })
})

test.describe("the sidebar on a phone", () => {
  test.use({ viewport: { width: 390, height: 844 } })

  test("is a sheet that the button opens and a choice closes", async ({ page }) => {
    await page.goto("/events")
    const { trigger, pages, heading, logo } = shell(page)
    const sheet = page.getByRole("dialog")
    await expect(heading).toHaveText("Events")
    await expect(sheet).toHaveCount(0)
    await expect(pages).toHaveCount(0)

    await trigger.click()

    await expect(sheet).toBeVisible()
    await expect(sheet.getByRole("navigation", { name: "Main" }).getByRole("link")).toHaveText(
      PAGES.map((page) => page.title)
    )
    await expect(logo).toHaveCount(1)
    await expect(sheet.getByRole("button", { name: new RegExp(ADMIN.email) })).toBeVisible()

    await sheet.getByRole("link", { name: "Sources" }).click()

    await expect(page).toHaveURL(/\/sources$/)
    await expect(heading).toHaveText("Sources")
    await expect(sheet).toHaveCount(0)
  })

  test("closes with Escape", async ({ page }) => {
    await page.goto("/events")
    const sheet = page.getByRole("dialog")
    await shell(page).trigger.click()
    await expect(sheet).toBeVisible()

    await page.keyboard.press("Escape")

    await expect(sheet).toHaveCount(0)
  })
})

test.describe("the user menu", () => {
  test("shows who is signed in, with initials for a picture", async ({ page }) => {
    await page.goto("/events")
    const { userButton } = shell(page)

    await expect(userButton).toContainText(ADMIN.email)
    await expect(userButton.locator('[data-slot="avatar-fallback"]')).toHaveText(ADMIN_INITIALS)
    await expect(userButton.locator("img")).toHaveCount(0)
  })

  test("has the theme, the API keys, the guides and the sign-out", async ({ page }) => {
    await page.goto("/events")

    const menu = await openUserMenu(page)

    await expect(menu.getByRole("menuitem")).toHaveText([
      "Theme",
      "API keys",
      /^Documentation/,
      "Log out",
    ])
    await expect(menu).toContainText(ADMIN.email)
  })

  test("switches the theme, and the choice stays", async ({ page }) => {
    await page.emulateMedia({ colorScheme: "light" })
    await page.goto("/events")
    const html = page.locator("html")
    const choose = async (theme: string) => {
      const menu = await openUserMenu(page)
      await menu.getByRole("menuitem", { name: "Theme" }).click()
      await atRest(shell(page).themes)
      await shell(page).themes.getByRole("menuitemradio", { name: theme }).click()
      // A choice leaves the menu open, so that the next one is a click away.
      await expect(menu).toBeVisible()
      await closeUserMenu(page)
    }
    await expect(html).not.toHaveClass(/dark/)

    await choose("Dark")
    await expect(html).toHaveClass(/dark/)

    await page.reload()
    await expect(shell(page).heading).toHaveText("Events")
    await expect(html).toHaveClass(/dark/)

    await choose("Light")
    await expect(html).not.toHaveClass(/dark/)

    await choose("System")
    await expect(html).not.toHaveClass(/dark/)
    await page.emulateMedia({ colorScheme: "dark" })
    await expect(html).toHaveClass(/dark/)
  })

  test("is the one way to switch the theme: no key does it", async ({ page }) => {
    await page.emulateMedia({ colorScheme: "light" })
    await page.goto("/events")
    const { heading, sidebar } = shell(page)
    await expect(heading).toHaveText("Events")

    await page.keyboard.press("d")
    await page.keyboard.press("Shift+D")
    // The keys of the sidebar come after them, so that the page has had both when it collapses.
    await page.keyboard.press("ControlOrMeta+b")
    await expect(sidebar).toHaveAttribute("data-state", "collapsed")

    // A key that switched would switch twice and end where it began, but it stores a choice.
    await expect(page.locator("html")).not.toHaveClass(/dark/)
    expect(await page.evaluate(() => localStorage.getItem("theme"))).toBeNull()
  })

  test("marks the theme that is chosen", async ({ page }) => {
    await page.goto("/events")

    const menu = await openUserMenu(page)
    await menu.getByRole("menuitem", { name: "Theme" }).click()

    const { themes } = shell(page)
    await expect(themes.getByRole("menuitemradio")).toHaveText(["Light", "Dark", "System"])
    await expect(themes.getByRole("menuitemradio", { checked: true })).toHaveText(["System"])
  })

  test("leads to the API keys", async ({ page }) => {
    await page.goto("/events")

    const menu = await openUserMenu(page)
    await menu.getByRole("menuitem", { name: "API keys" }).click()

    await expect(page).toHaveURL(/\/settings#api-keys$/)
    await expect(shell(page).heading).toHaveText("Settings")
    await expect(shell(page).current).toHaveText(["Settings"])
  })

  test("leads to the guides, in a tab of their own", async ({ page }) => {
    await page.goto("/events")

    const menu = await openUserMenu(page)
    const guides = menu.getByRole("menuitem", { name: "Documentation" })

    await expect(guides).toHaveAttribute("href", DOCS)
    await expect(guides).toHaveAttribute("target", "_blank")
    await expect(guides).toHaveAttribute("rel", "noreferrer")
  })

  test("signs out", async ({ page }) => {
    await page.goto("/sources")

    const menu = await openUserMenu(page)
    await menu.getByRole("menuitem", { name: "Log out" }).click()

    // To the sign-in page itself: who signs out does not want to come back to this page.
    await expect(page).toHaveURL(/\/login$/)
    const session = await (await page.request.get("/api/auth/session")).json()
    expect(session.user).toBe(null)

    await page.goto("/sources")
    await expect(page).toHaveURL(/\/login\?next=\/sources$/)
  })
})

test.describe("the item of the failed deliveries", () => {
  test("counts them, as the API does", async ({ page }) => {
    const { request } = page
    const failed = async () => (await (await request.get("/api/stats")).json()).failed.total
    await page.goto("/events")
    const { failedCount, item, heading } = shell(page)
    await expect(heading).toHaveText("Events")
    const before = await failed()
    if (before === 0) {
      await expect(failedCount).toHaveCount(0)
    }

    // A webhook for a destination that nobody listens at, with no second try.
    const source = await (
      await send(request, "POST", "/api/sources", { name: "Shop", verifier: "none" })
    ).json()
    const destination = await (
      await send(request, "POST", "/api/destinations", {
        name: "Nobody there",
        url: `http://127.0.0.1:${await closedPort()}/hook`,
      })
    ).json()
    await send(request, "POST", "/api/connections", {
      sourceId: source.id,
      destinationId: destination.id,
      retryPolicy: { maxAttempts: 1 },
    })
    expect((await request.post(`/in/${source.slug}`, { data: { order: 17 } })).status()).toBe(200)
    await expect.poll(failed, { timeout: 30_000 }).toBe(before + 1)

    // The sidebar asks again by itself. Nobody loads the page again.
    await expect(failedCount.locator('[aria-hidden="true"]')).toHaveText(String(before + 1), {
      timeout: 15_000,
    })
    await expect(failedCount.locator(".sr-only")).toHaveText(
      before === 0 ? "1 failed delivery" : `${before + 1} failed deliveries`
    )
    // The number stands at its item.
    const row = page.locator('[data-slot="sidebar-menu-item"]').filter({ has: failedCount })
    await expect(row.getByRole("link")).toHaveText("Failed deliveries")

    // Down to icons there is no room for the number, so the tooltip of the item has it.
    const { trigger, tooltip } = shell(page)
    await trigger.click()
    await expect(failedCount).toBeHidden()
    await item("Failed deliveries").hover()
    await expect(tooltip.filter({ hasText: "Failed deliveries" })).toHaveText(
      `Failed deliveries (${before + 1})`
    )
    await item("Events").hover()
    await expect(tooltip.filter({ hasText: "Events" })).toHaveText("Events")
  })
})
