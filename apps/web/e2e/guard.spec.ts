import { expect, test } from "@playwright/test"

import { ADMIN, send, signIn } from "./support/admin"
import { PAGES, shell } from "./support/shell"

const SESSION = "**/api/auth/session"

test.describe("a visitor who is not signed in", () => {
  test("is sent from the events to the sign-in page, with the way back", async ({ page }) => {
    await page.goto("/events")

    await expect(page).toHaveURL(/\/login\?next=\/events$/)
  })

  for (const { path } of PAGES) {
    test(`is sent away from ${path}`, async ({ page }) => {
      await page.goto(path)

      await expect(page).toHaveURL(new RegExp(`/login\\?next=${path}$`))
    })
  }

  test("is sent from the address of Postfly alone to the sign-in page", async ({ page }) => {
    await page.goto("/")

    await expect(page).toHaveURL(/\/login\?next=\/dashboard$/)
  })

  test("comes back to the query string and the fragment of the page", async ({ page }) => {
    await page.goto("/events?state=FAILED&q=a b#top")

    await expect(page).toHaveURL(/\/login\?next=/)
    expect(new URL(page.url()).searchParams.get("next")).toBe("/events?state=FAILED&q=a%20b#top")
    expect([...new URL(page.url()).searchParams.keys()]).toEqual(["next"])
  })

  test("sees gray bars and no page until the API has answered", async ({ page }) => {
    let answer = () => {}
    const asked = new Promise<void>((resolve) => (answer = resolve))
    await page.route(SESSION, async (route) => {
      await asked
      await route.continue()
    })
    const { loading, pages, heading, userButton } = shell(page)

    await page.goto("/sources")

    await expect(loading).toBeVisible()
    await expect(pages).toHaveCount(0)
    await expect(heading).toHaveCount(0)
    await expect(userButton).toHaveCount(0)
    await expect(page).toHaveURL(/\/sources$/)

    answer()
    await expect(page).toHaveURL(/\/login\?next=\/sources$/)
  })

  test("is asked nothing but who is signed in", async ({ page }) => {
    const asked: string[] = []
    page.on("request", (request) => {
      const { pathname } = new URL(request.url())
      if (pathname.startsWith("/api/")) {
        asked.push(pathname)
      }
    })

    await page.goto("/events")
    await expect(page).toHaveURL(/\/login\?next=\/events$/)

    expect(new Set(asked)).toEqual(new Set(["/api/auth/session"]))
  })
})

test.describe("an instance without an admin", () => {
  test("sends every visitor to the setup", async ({ page }) => {
    await page.route(SESSION, (route) =>
      route.fulfill({ json: { setupRequired: true, user: null } })
    )

    await page.goto("/events")

    await expect(page).toHaveURL(/\/setup$/)
  })
})

test.describe("the admin who is signed in", () => {
  test.beforeEach(async ({ page }) => {
    await signIn(page)
  })

  test("stays on the page", async ({ page }) => {
    await page.goto("/sources")

    await expect(shell(page).heading).toHaveText("Sources")
    await expect(page).toHaveURL(/\/sources$/)
  })

  test("is sent from the address of Postfly alone to the dashboard", async ({ page }) => {
    await page.goto("/")

    await expect(page).toHaveURL(/\/dashboard$/)
    await expect(shell(page).heading).toHaveText("Dashboard")
  })

  test("sees the page after the gray bars", async ({ page }) => {
    let answer = () => {}
    const asked = new Promise<void>((resolve) => (answer = resolve))
    await page.route(SESSION, async (route) => {
      await asked
      await route.continue()
    })
    const { loading, heading, item } = shell(page)

    await page.goto("/sources")
    await expect(loading).toBeVisible()
    await expect(heading).toHaveCount(0)

    answer()
    await expect(heading).toHaveText("Sources")
    await expect(item("Sources")).toBeVisible()
    await expect(loading).toHaveCount(0)
  })

  test("is sent to the sign-in page when the sign-in was ended elsewhere", async ({ page }) => {
    await page.goto("/sources")
    await expect(shell(page).heading).toHaveText("Sources")

    // As a sign-out in another tab does it. The sidebar asks for the failed deliveries again
    // and again, is told that nobody is signed in, and the app asks who is.
    await send(page.request, "POST", "/api/auth/logout")

    await expect(page).toHaveURL(/\/login\?next=\/sources$/, { timeout: 15_000 })
  })

  test("is told when Postfly cannot be reached, and can try again", async ({ page }) => {
    await page.route(SESSION, (route) => route.abort())
    const { heading } = shell(page)

    await page.goto("/sources")

    const alert = page.getByRole("alert").filter({ hasText: "Postfly could not be reached." })
    await expect(alert).toBeVisible({ timeout: 15_000 })
    await expect(heading).toHaveCount(0)
    await expect(page).toHaveURL(/\/sources$/)

    await page.unroute(SESSION)
    await alert.getByRole("button", { name: "Try again" }).click()

    await expect(heading).toHaveText("Sources")
    await expect(alert).toHaveCount(0)
  })

  test("signs in with the address and the password of the setup", async ({ page }) => {
    const session = await (await page.request.get("/api/auth/session")).json()

    expect(session.user.email).toBe(ADMIN.email)
  })
})
