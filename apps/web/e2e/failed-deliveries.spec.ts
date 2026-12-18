import { expect, test } from "@playwright/test"

import { send, signIn } from "./support/admin"
import { bodiesTo, holdBack, refuse } from "./support/auth"
import { comeBack, scrollsSideways } from "./support/browser"
import { createDestination, startDestination, unique } from "./support/data"
import {
  failedAt,
  failedCount,
  failedPage,
  failingDestination,
  statsJustAsked,
} from "./support/failed"
import { chooseFrom, shell } from "./support/shell"

const PATH = "/failed-deliveries"
const HOUR = 60 * 60 * 1000
const UNREACHABLE = "Postfly could not be reached."

/** An id as the page writes it when it has nothing else to call a destination by. */
const shortId = (id: string) => `${id.slice(0, 8)}…${id.slice(-4)}`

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

test.describe("the list of failed deliveries", () => {
  test("has a row for each destination where deliveries failed, with how many and when", async ({
    page,
  }) => {
    const { destination } = await failingDestination(page.request, hook.url("/fail"), 2)
    const counted = await failedAt(page.request, destination.id)
    await page.goto(PATH)
    const list = failedPage(page)

    await expect(page).toHaveTitle("Failed deliveries · Postfly")
    await expect(shell(page).heading).toHaveText("Failed deliveries")
    await expect(list.row(destination.name)).toHaveCount(1)
    await expect(list.cell(destination.name, 1)).toHaveText("Active")
    await expect(list.cell(destination.name, 2)).toHaveText("2")
    await expect(list.cell(destination.name, 3).locator("time")).toHaveAttribute(
      "datetime",
      counted?.lastFailedAt ?? ""
    )
    await expect(list.cell(destination.name, 4).locator("time")).toHaveAttribute(
      "datetime",
      counted?.firstFailedAt ?? ""
    )
    await expect(list.retry(destination.name)).toBeEnabled()
  })

  test("has the destinations in the order of the API, the one with the most first", async ({
    page,
  }) => {
    await failingDestination(page.request, hook.url("/fail"), 1)
    await page.goto(PATH)
    const list = failedPage(page)
    const links = list.rows.locator("td:first-child a")

    // Deliveries of other tests can fail meanwhile, until the page has asked again.
    await expect(async () => {
      const stats = (await (await page.request.get("/api/stats")).json()) as {
        failed: { byDestination: { destinationId: string }[] }
      }
      const ids = (await links.evaluateAll((all) => all.map((a) => a.getAttribute("href")))).map(
        (href) => new URL(href ?? "", "http://postfly.test").searchParams.get("id")
      )
      expect(ids).toEqual(stats.failed.byDestination.map((at) => at.destinationId))
    }).toPass({ timeout: 15_000 })
  })

  test("leads to the page of a destination", async ({ page }) => {
    const { destination } = await failingDestination(page.request, hook.url("/fail"), 1)
    await page.goto(PATH)

    await failedPage(page).row(destination.name).getByRole("link").click()

    await expect(page).toHaveURL(`/destinations/view?id=${destination.id}`)
    await expect(shell(page).heading).toHaveText(destination.name)
  })

  test("leads to the events with a failed delivery, and to the guide", async ({ page }) => {
    await page.goto(PATH)
    const list = failedPage(page)

    await expect(list.guide).toHaveAttribute("href", /\/docs\/deliveries\.md#sending-again$/)
    await expect(list.guide).toHaveAttribute("target", "_blank")
    await list.failedEvents.click()

    await expect(page).toHaveURL("/events?state=FAILED")
  })

  test("shows a destination that is new since the page opened, by its name", async ({ page }) => {
    await page.goto(PATH)
    const list = failedPage(page)
    await expect(list.loading).toHaveCount(0)

    const { destination } = await failingDestination(page.request, hook.url("/fail"), 1)

    // The next time that the sidebar asks for the stats.
    await expect(list.row(destination.name)).toHaveCount(1, { timeout: 10_000 })
    await expect(list.cell(destination.name, 2)).toHaveText("1")
  })

  test("calls a destination that the API does not have by the start of its id", async ({
    page,
  }) => {
    const { destination } = await failingDestination(page.request, hook.url("/fail"), 1)
    await page.route(`**/api/destinations/${destination.id}`, (route) =>
      route.fulfill({
        status: 404,
        json: {
          error: {
            code: "not_found",
            message: "There is no destination with this id.",
            details: {},
          },
        },
      })
    )
    await page.goto(PATH)
    const list = failedPage(page)

    await expect(list.table.getByText("Unknown destination")).toHaveAttribute(
      "title",
      destination.id
    )
    await expect(list.retry(`destination ${shortId(destination.id)}`)).toBeVisible()
    await expect(list.row(destination.name)).toHaveCount(0)
  })

  test("says that nothing failed when nothing did", async ({ page }) => {
    await page.route("**/api/stats", (route) =>
      route.fulfill({
        json: {
          queue: { pending: 0, inFlight: 0, retrying: 0 },
          failed: { total: 0, byDestination: [] },
        },
      })
    )
    await page.goto(PATH)
    const list = failedPage(page)

    await expect(list.nothing).toContainText("Nothing failed")
    await expect(list.table).toHaveCount(0)
    await expect(shell(page).failedCount).toHaveCount(0)
  })

  test("shows the words of the API when it refuses the stats", async ({ page }) => {
    await refuse(page, "**/api/stats", "GET", "The stats are refused for the test.")
    await page.goto(PATH)
    const list = failedPage(page)

    await expect(list.problem).toHaveText("The stats are refused for the test.")
    await expect(list.problem.getByRole("button", { name: "Try again" })).toHaveCount(0)
    await expect(list.table).toHaveCount(0)
  })

  test("says when the stats could not be loaded, and tries again", async ({ page }) => {
    await page.route("**/api/stats", (route) => route.abort())
    await page.goto(PATH)
    const list = failedPage(page)

    await expect(list.problem).toContainText(UNREACHABLE, { timeout: 15_000 })

    await page.unroute("**/api/stats")
    await list.problem.getByRole("button", { name: "Try again" }).click()

    // At once, and not when the sidebar asks the next time, 5 seconds after its last answer.
    await expect(list.table.or(list.nothing)).toBeVisible({ timeout: 2_000 })
    await expect(list.problem).toHaveCount(0)
  })

  test("fits the width of a phone", async ({ page }) => {
    const { destination } = await failingDestination(page.request, hook.url("/fail"), 1, {
      name: unique("A destination with a name that is far too long for the width of a phone"),
    })
    await page.setViewportSize({ width: 375, height: 800 })
    await page.goto(PATH)
    const list = failedPage(page)

    await expect(list.row(destination.name)).toHaveCount(1)
    expect(await scrollsSideways(page)).toBe(false)
    // Nor does the table, so that every button is in view: the times are left out, and a
    // long name is cut off.
    expect(
      await list.tableBox.evaluate((box) => box.scrollWidth <= box.clientWidth),
      "the table scrolls sideways"
    ).toBe(true)
  })
})

test.describe("a retry of the failed deliveries to a destination", () => {
  test("asks first, and sends nothing when it is cancelled", async ({ page }) => {
    const { destination } = await failingDestination(page.request, hook.url("/fail"), 2)
    const sent = bodiesTo(page, "/api/deliveries/bulk-retry", "POST")
    await page.goto(PATH)
    const list = failedPage(page)

    await list.retry(destination.name).click()

    await expect(list.dialog.getByRole("heading")).toHaveText(
      `Retry the failed deliveries to ${destination.name}?`
    )
    await expect(list.chosen).toHaveText("All of them")
    await expect(list.dialog).not.toContainText("paused")
    await list.cancel.click()

    await expect(list.dialog).toHaveCount(0)
    expect(sent()).toEqual([])
    expect(await failedCount(page.request, destination.id)).toBe(2)
    await expect(list.cell(destination.name, 2)).toHaveText("2")
  })

  test("sends every failed delivery to the destination again", async ({ page }) => {
    const request = page.request
    const { destination } = await failingDestination(request, hook.url("/fail"), 2)
    // The retries have somewhere to go.
    await send(request, "PATCH", `/api/destinations/${destination.id}`, { url: hook.url("/ok") })
    const before = hook.asked("/ok")
    const sent = bodiesTo(page, "/api/deliveries/bulk-retry", "POST")
    await page.goto(PATH)
    const list = failedPage(page)
    const count = shell(page).failedCount.locator('[aria-hidden="true"]')
    const total = Number(await count.textContent())

    await list.retry(destination.name).click()
    await statsJustAsked(page)
    await list.send.click()

    await expect(list.toast).toContainText(
      `2 deliveries to ${destination.name} are on the way again.`
    )
    await expect(list.toast).toHaveAttribute("data-type", "success")
    await expect(list.dialog).toHaveCount(0)
    expect(sent()).toEqual([{ destinationId: destination.id }])
    // At once, and not when the sidebar asks the next time.
    await expect(list.row(destination.name)).toHaveCount(0, { timeout: 2_000 })
    await expect(count).not.toHaveText(String(total), { timeout: 2_000 })
    await expect.poll(() => hook.asked("/ok"), { timeout: 20_000 }).toBe(before + 2)
  })

  test("sends again only those that failed in the while that is chosen", async ({ page }) => {
    const request = page.request
    const { destination } = await failingDestination(request, hook.url("/fail"), 2)
    // Two hours from now, for the page: the deliveries failed more than an hour before.
    const now = Date.now() + 2 * HOUR
    await page.clock.setFixedTime(now)
    const sent = bodiesTo(page, "/api/deliveries/bulk-retry", "POST")
    await page.goto(PATH)
    const list = failedPage(page)

    await list.retry(destination.name).click()
    await chooseFrom(page, list.which, "Failed in the last hour")
    await expect(list.chosen).toHaveText("Failed in the last hour")
    await list.send.click()

    await expect(list.toast).toContainText(
      `Nothing was retried: no delivery to ${destination.name} failed in the last hour that ` +
        "was not sent again already."
    )
    await expect(list.toast).toHaveAttribute("data-type", "info")
    await expect(list.dialog).toHaveCount(0)
    expect(sent()).toEqual([
      { destinationId: destination.id, from: new Date(now - HOUR).toISOString() },
    ])
    expect(await failedCount(request, destination.id)).toBe(2)

    // A question of its own: all of them again, until another while is chosen.
    await list.retry(destination.name).click()
    await expect(list.chosen).toHaveText("All of them")
    await chooseFrom(page, list.which, "Failed in the last 24 hours")
    await list.send.click()

    await expect(list.toast.filter({ hasText: "2 deliveries" })).toHaveText(
      `2 deliveries to ${destination.name} are on the way again.`
    )
    expect(sent().at(-1)).toEqual({
      destinationId: destination.id,
      from: new Date(now - 24 * HOUR).toISOString(),
    })
    await expect(list.dialog).toHaveCount(0)
    await expect(list.row(destination.name)).toHaveCount(0)
  })

  test("says that nothing was retried when nothing was left to retry", async ({ page }) => {
    const request = page.request
    const { destination } = await failingDestination(request, hook.url("/fail"), 1)
    await page.goto(PATH)
    const list = failedPage(page)
    await list.retry(destination.name).click()
    // Retried elsewhere while the question is open, and not to fail again.
    await send(request, "PATCH", `/api/destinations/${destination.id}`, { url: hook.url("/ok") })
    await send(request, "POST", "/api/deliveries/bulk-retry", { destinationId: destination.id })

    await list.send.click()

    await expect(list.toast).toContainText(
      `Nothing was retried: every delivery to ${destination.name} that failed was sent again ` +
        "already."
    )
    await expect(list.toast).toHaveAttribute("data-type", "info")
    await expect(list.dialog).toHaveCount(0)
  })

  test("stays while it is asked, also when nothing is left on the list", async ({ page }) => {
    const destination = await createDestination(page.request, hook.url("/fail"))
    const some = {
      queue: { pending: 0, inFlight: 0, retrying: 0 },
      failed: {
        total: 3,
        byDestination: [
          {
            destinationId: destination.id,
            count: 3,
            firstFailedAt: "2026-03-01T09:14:07.120Z",
            lastFailedAt: "2026-03-01T11:52:40.003Z",
          },
        ],
      },
    }
    let stats = some
    await page.route("**/api/stats", (route) => route.fulfill({ json: stats }))
    await page.goto(PATH)
    const list = failedPage(page)
    await list.retry(destination.name).click()

    stats = { ...some, failed: { total: 0, byDestination: [] } }
    await comeBack(page)

    await expect(list.nothingBehind).toContainText("Nothing failed")
    await expect(list.dialog).toBeVisible()
    await list.send.click()
    await expect(list.toast).toContainText(
      `Nothing was retried: every delivery to ${destination.name} that failed was sent again ` +
        "already."
    )
  })

  test("says that a paused destination keeps what is retried until it is resumed", async ({
    page,
  }) => {
    const { destination } = await failingDestination(page.request, hook.url("/fail"), 1)
    await send(page.request, "POST", `/api/destinations/${destination.id}/pause`)
    await page.goto(PATH)
    const list = failedPage(page)

    await expect(list.cell(destination.name, 1)).toHaveText("Paused")
    await list.retry(destination.name).click()

    await expect(list.dialog).toContainText(
      `${destination.name} is paused. What is retried waits until it is resumed.`
    )
  })

  test("keeps its button off while the answer is on its way", async ({ page }) => {
    const { destination } = await failingDestination(page.request, hook.url("/fail"), 1)
    await page.goto(PATH)
    const list = failedPage(page)
    const letGo = await holdBack(page, "**/api/deliveries/bulk-retry")

    await list.retry(destination.name).click()
    await list.send.click()

    await expect(list.send).toBeDisabled()
    letGo()
    await expect(list.dialog).toHaveCount(0)
  })

  test("shows the words of the API when it refuses, until it is asked again", async ({ page }) => {
    const { destination } = await failingDestination(page.request, hook.url("/fail"), 1)
    await refuse(page, "**/api/deliveries/bulk-retry", "POST", "Refused for the test.")
    await page.goto(PATH)
    const list = failedPage(page)

    await list.retry(destination.name).click()
    await list.send.click()

    await expect(list.refusal).toHaveText("Refused for the test.")
    await expect(list.send).toBeEnabled()
    await list.cancel.click()
    await expect(list.dialog).toHaveCount(0)

    await list.retry(destination.name).click()
    await expect(list.dialog).toBeVisible()
    await expect(list.refusal).toHaveCount(0)
  })

  test("stays open with the words of the API when the destination is gone", async ({ page }) => {
    const request = page.request
    const { destination, connection } = await failingDestination(request, hook.url("/fail"), 1)
    await page.goto(PATH)
    const list = failedPage(page)
    await statsJustAsked(page)
    await list.retry(destination.name).click()
    // The deliveries go with their connection, and then the destination can go too.
    await send(request, "DELETE", `/api/connections/${connection.id}`)
    await send(request, "DELETE", `/api/destinations/${destination.id}`)
    // Until the page asks again.
    await expect(list.rowBehind(destination.name)).toHaveCount(1)

    await list.send.click()

    await expect(list.refusal).toHaveText("There is no destination with this id.")
    // The row is gone, and the question is still there.
    await expect(list.rowBehind(destination.name)).toHaveCount(0, { timeout: 2_000 })
    await expect(list.dialog).toBeVisible()
    await list.cancel.click()
    await expect(list.dialog).toHaveCount(0)
  })
})
