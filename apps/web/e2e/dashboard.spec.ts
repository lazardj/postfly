import { expect, type Page, test } from "@playwright/test"

import { signIn } from "./support/admin"
import { refuse } from "./support/auth"
import { scrollsSideways, SMALL_PHONE } from "./support/browser"
import { dashboardPage } from "./support/dashboard"
import { startDestination } from "./support/data"
import { failingDestination } from "./support/failed"
import { shell } from "./support/shell"

const PATH = "/dashboard"
const UNREACHABLE = "Postfly could not be reached."

/** Stats with a number of its own for each state, so that none is taken for another. */
const STATS = {
  queue: { pending: 4, inFlight: 3, retrying: 2 },
  failed: { total: 1234, byDestination: [] },
}

/** Answers the stats in the place of the API. */
const answerStats = (page: Page, stats = STATS) =>
  page.route("**/api/stats", (route) => route.fulfill({ json: stats }))

/** How many deliveries failed and were not sent again, as the API says now. */
async function failedTotal(page: Page): Promise<number> {
  const stats = (await (await page.request.get("/api/stats")).json()) as typeof STATS
  return stats.failed.total
}

let hook: Awaited<ReturnType<typeof startDestination>>

test.beforeAll(async () => {
  hook = await startDestination()
})

test.afterAll(async () => {
  await hook.close()
})

test.beforeEach(async ({ page }) => {
  await signIn(page)
})

test.describe("the dashboard", () => {
  test("is the first page of the sidebar", async ({ page }) => {
    await page.goto(PATH)

    await expect(page).toHaveTitle("Dashboard · Postfly")
    await expect(shell(page).heading).toHaveText("Dashboard")
    await expect(shell(page).current).toHaveText("Dashboard")
    await expect(shell(page).pages.getByRole("link").first()).toHaveText("Dashboard")
  })

  test("shows how many deliveries are in each state, the one that asks for a look first", async ({
    page,
  }) => {
    await answerStats(page)
    await page.goto(PATH)
    const dashboard = dashboardPage(page)

    await expect(dashboard.numbers).toHaveCount(4)
    await expect(dashboard.number("Failed")).toContainText("1,234")
    await expect(dashboard.number("Retrying")).toContainText("2")
    await expect(dashboard.number("In flight")).toContainText("3")
    await expect(dashboard.number("Pending")).toContainText("4")
    await expect(dashboard.counts).toHaveText(["1,234", "2", "3", "4"])
    // Each state says what it is in words and with an icon, not by its color alone.
    await expect(dashboard.number("Failed")).toContainText("Out of attempts, and not sent again")
    await expect(dashboard.numbers.locator("svg")).toHaveCount(4)
  })

  test("leads the failed deliveries to their page", async ({ page }) => {
    await answerStats(page)
    await page.goto(PATH)

    await dashboardPage(page).number("Failed").click()

    await expect(page).toHaveURL("/failed-deliveries")
    await expect(shell(page).heading).toHaveText("Failed deliveries")
  })

  for (const [state, value] of [
    ["Retrying", "RETRYING"],
    ["In flight", "IN_FLIGHT"],
    ["Pending", "PENDING"],
  ] as const) {
    test(`leads ${state} to the events with a delivery in that state`, async ({ page }) => {
      await answerStats(page)
      await page.goto(PATH)

      await dashboardPage(page).number(state).click()

      await expect(page).toHaveURL(`/events?state=${value}`)
      await expect(shell(page).heading).toHaveText("Events")
    })
  }

  test("shows the numbers of the API, and follows them as the sidebar asks", async ({ page }) => {
    await failingDestination(page.request, hook.url("/fail"), 1)
    await page.goto(PATH)
    const failed = dashboardPage(page).number("Failed")

    // Deliveries of other tests can fail meanwhile, until the page has asked again.
    await expect(async () => {
      const total = await failedTotal(page)
      expect(total).toBeGreaterThan(0)
      await expect(failed).toContainText(total.toLocaleString("en-US"), { timeout: 1_000 })
    }).toPass({ timeout: 15_000 })
    const before = await failedTotal(page)

    await failingDestination(page.request, hook.url("/fail"), 2)

    // The next times that the sidebar asks for the stats.
    await expect(async () => {
      const total = await failedTotal(page)
      expect(total).toBeGreaterThanOrEqual(before + 2)
      await expect(failed).toContainText(total.toLocaleString("en-US"), { timeout: 1_000 })
    }).toPass({ timeout: 20_000 })
  })

  test("shows the words of the API when it refuses the stats", async ({ page }) => {
    await refuse(page, "**/api/stats", "GET", "The stats are refused for the test.")
    await page.goto(PATH)
    const dashboard = dashboardPage(page)

    await expect(dashboard.problem).toHaveText("The stats are refused for the test.")
    await expect(dashboard.problem.getByRole("button", { name: "Try again" })).toHaveCount(0)
    await expect(dashboard.numbers).toHaveCount(0)
  })

  test("says when the stats could not be loaded, and tries again", async ({ page }) => {
    await page.route("**/api/stats", (route) => route.abort())
    await page.goto(PATH)
    const dashboard = dashboardPage(page)

    await expect(dashboard.problem).toContainText(UNREACHABLE, { timeout: 15_000 })
    await expect(dashboard.numbers).toHaveCount(0)

    await page.unroute("**/api/stats")
    await dashboard.problem.getByRole("button", { name: "Try again" }).click()

    // At once, and not when the sidebar asks the next time, 5 seconds after its last answer.
    await expect(dashboard.numbers).toHaveCount(4, { timeout: 2_000 })
    await expect(dashboard.problem).toHaveCount(0)
  })

  test("fits the width of a phone, also with large numbers", async ({ page }) => {
    await answerStats(page, {
      queue: { pending: 1_234_567, inFlight: 1_234_567, retrying: 1_234_567 },
      failed: { total: 1_234_567, byDestination: [] },
    })
    await page.setViewportSize(SMALL_PHONE)
    await page.goto(PATH)

    await expect(dashboardPage(page).counts).toHaveText(Array(4).fill("1,234,567"))
    expect(await scrollsSideways(page)).toBe(false)
  })
})
