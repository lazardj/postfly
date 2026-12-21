import { randomUUID as randomId } from "node:crypto"

import { expect, type Page, test } from "@playwright/test"

import { signIn } from "./support/admin"
import { refuse, requestsTo } from "./support/auth"
import { comeBack, scrollsSideways, SMALL_PHONE } from "./support/browser"
import { dashboardPage } from "./support/dashboard"
import {
  createConnection,
  createDestination,
  createSource,
  deliveryStates,
  sendWebhook,
  type Source,
  startDestination,
  unique,
} from "./support/data"
import { failingDestination } from "./support/failed"
import { chooseFrom, shell } from "./support/shell"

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

const ACTIVITY = "/api/stats/activity"
const HOUR = 3_600_000

interface SourceCount {
  sourceId: string
  count: number
}

interface Attempts {
  succeeded: number
  otherStatus: number
  noAnswer: number
}

const NO_ATTEMPTS: Attempts = { succeeded: 0, otherStatus: 0, noAnswer: 0 }

/**
 * An answer of the API in the place of the real one: parts of a number of hours from a start,
 * in Berlin, with the webhooks and the attempts of the parts that the test names by their place.
 */
function activityOf(
  period: string,
  start: string,
  hours: number,
  parts: number,
  events: Record<number, SourceCount[]> = {},
  attempts: Record<number, Attempts> = {}
) {
  const first = Date.parse(start)
  return {
    period,
    timeZone: "Europe/Berlin",
    parts: Array.from({ length: parts }, (_, index) => ({
      start: new Date(first + index * hours * HOUR).toISOString(),
      end: new Date(first + (index + 1) * hours * HOUR).toISOString(),
      events: events[index] ?? [],
      attempts: attempts[index] ?? NO_ATTEMPTS,
    })),
  }
}

type ActivityAnswer = ReturnType<typeof activityOf>

/** The 24 hours that end at 15:00 in Berlin on 1 March 2026, by the hour. */
const day = (events: Record<number, SourceCount[]> = {}, attempts: Record<number, Attempts> = {}) =>
  activityOf("24h", "2026-02-28T14:00:00Z", 1, 24, events, attempts)

/** Attempts of every result: those of the hour from 11:00 to 12:00, and of the last hour. */
const TRIED = {
  20: { succeeded: 6, otherStatus: 2, noAnswer: 1 },
  23: { succeeded: 4, otherStatus: 0, noAnswer: 0 },
}

/** Answers the activity in the place of the API. */
const answerActivity = (page: Page, activity: ReturnType<typeof activityOf>) =>
  page.route(`**${ACTIVITY}?*`, (route) => route.fulfill({ json: activity }))

/** The query strings of the requests for the activity that the page sends from now on. */
function activityQueries(page: Page) {
  const sent: URLSearchParams[] = []
  page.on("request", (request) => {
    const url = new URL(request.url())
    if (url.pathname === ACTIVITY) {
      sent.push(url.searchParams)
    }
  })
  return sent
}

/** What the API answers to the page about the activity from now on, an answer after the other. */
function activityAnswers(page: Page) {
  const answers: ActivityAnswer[] = []
  page.on("response", async (response) => {
    if (new URL(response.url()).pathname === ACTIVITY && response.ok()) {
      answers.push((await response.json()) as ActivityAnswer)
    }
  })
  return answers
}

/** How many webhooks came in during the last 24 hours of Berlin, as the API counts them. */
async function webhooksOfTheDay(page: Page): Promise<number> {
  const response = await page.request.get(`${ACTIVITY}?period=24h&timeZone=Europe/Berlin`)
  const activity = (await response.json()) as ReturnType<typeof activityOf>
  return activity.parts.flatMap((part) => part.events).reduce((sum, s) => sum + s.count, 0)
}

test.describe("the activity", () => {
  test.use({ timezoneId: "Europe/Berlin" })

  test("shows what came in and how it was sent, as the API counts it", async ({ page }) => {
    const source = await createSource(page.request)
    const destination = await createDestination(page.request, hook.url("/ok"))
    await createConnection(page.request, source, destination)
    const sent: string[] = []
    for (let i = 0; i < 3; i++) {
      sent.push(await sendWebhook(page.request, source))
    }
    for (const eventId of sent) {
      await expect.poll(() => deliveryStates(page.request, eventId)).toEqual(["SUCCEEDED"])
    }
    const asked = activityQueries(page)
    const answers = activityAnswers(page)
    await page.goto(PATH)
    const dashboard = dashboardPage(page)

    await expect.poll(() => answers.length).toBe(1)
    const parts = answers[0]!.parts
    const webhooks = parts.flatMap((part) => part.events).reduce((sum, s) => sum + s.count, 0)
    const attempts = { ...NO_ATTEMPTS }
    for (const part of parts) {
      for (const result of ["succeeded", "otherStatus", "noAnswer"] as const) {
        attempts[result] += part.attempts[result]
      }
    }
    const all = attempts.succeeded + attempts.otherStatus + attempts.noAnswer
    const count = (value: number) => value.toLocaleString("en-US")
    expect(webhooks).toBeGreaterThanOrEqual(3)
    expect(attempts.succeeded).toBeGreaterThanOrEqual(3)

    await expect(dashboard.webhookSummary).toHaveText(
      `${count(webhooks)} webhooks in the last 24 hours, by the hour.`
    )
    await expect(dashboard.attemptSummary).toHaveText(
      `${count(all)} attempts in the last 24 hours, by the hour.`
    )
    await expect(dashboard.rateSummary).toHaveText(
      `Of the ${count(all)} attempts in the last 24 hours.`
    )
    await expect(dashboard.results).toHaveCount(3)
    await expect(dashboard.results.nth(0)).toContainText(`Succeeded${count(attempts.succeeded)}`)
    await expect(dashboard.results.nth(1)).toContainText(
      `Another status${count(attempts.otherStatus)}`
    )
    await expect(dashboard.results.nth(2)).toContainText(`No answer${count(attempts.noAnswer)}`)
    const rate = Number.parseFloat((await dashboard.rateNumber.textContent()) ?? "")
    expect(Math.abs(rate - (100 * attempts.succeeded) / all)).toBeLessThanOrEqual(0.05)

    await expect(dashboard.chosenPeriod).toHaveText("Last 24 hours")
    await expect(dashboard.activity).toContainText(
      "What came in and how it was sent, by the hours and the days of Europe/Berlin, the time " +
        "zone of this browser."
    )
    expect(asked.map(String)).toEqual(["period=24h&timeZone=Europe%2FBerlin"])
    // The hour of now, with the webhooks that were just sent and delivered, is the last one.
    await expect(dashboard.parts.last().locator("td")).not.toHaveText("0")
    await expect(dashboard.bars.last()).toBeVisible()
    await expect(dashboard.attemptParts.last().locator("td").first()).not.toHaveText("0")
  })

  test("shows a bar for each hour, with its time and its webhooks when it is pointed at", async ({
    page,
  }) => {
    const [orders, invoices] = [await createSource(page.request), await createSource(page.request)]
    await answerActivity(
      page,
      day({
        20: [{ sourceId: orders.id, count: 2 }],
        23: [
          { sourceId: invoices.id, count: 5 },
          { sourceId: orders.id, count: 1 },
        ],
      })
    )
    await page.goto(PATH)
    const dashboard = dashboardPage(page)

    await expect(dashboard.webhookSummary).toHaveText(
      "8 webhooks in the last 24 hours, by the hour."
    )
    await expect(dashboard.bars).toHaveCount(2)
    // The hour of the last part. Recharts leaves out the ticks that do not fit, from the start.
    await expect(dashboard.ticks.last()).toHaveText("14:00")
    for (const tick of await dashboard.ticks.allTextContents()) {
      expect(tick).toMatch(/^\d\d:00$/)
    }

    await dashboard.bars.last().hover()

    await expect(dashboard.tooltip).toContainText("Mar 1, 14:00 – 15:00")
    await expect(dashboard.tooltip).toContainText(/Webhooks\s*6/)
  })

  test("has the parts as a table, for those who do not see the chart", async ({ page }) => {
    await answerActivity(page, day({ 23: [{ sourceId: randomId(), count: 1_234 }] }))
    await page.goto(PATH)
    const dashboard = dashboardPage(page)

    await expect(
      dashboard.webhooks.getByRole("table", { name: "Webhooks by the hour" })
    ).toBeAttached()
    await expect(dashboard.parts).toHaveCount(24)
    await expect(dashboard.parts.first()).toHaveText(/^Feb 28, 15:00\s–\s16:00\s*0$/)
    await expect(dashboard.parts.last()).toHaveText(/^Mar 1, 14:00\s–\s15:00\s*1,234$/)
    // The chart itself is not read out: the table says what it shows.
    await expect(dashboard.chart).toHaveAttribute("aria-hidden", "true")
  })

  test("writes the days of a week under the parts that begin them", async ({ page }) => {
    // 28 parts of 6 hours, from 12:00 in Berlin on 22 February to 12:00 on 1 March.
    const week = activityOf("7d", "2026-02-22T11:00:00Z", 6, 28, {
      0: [{ sourceId: randomId(), count: 1 }],
    })
    await answerActivity(page, week)
    await page.goto(`${PATH}?period=7d`)
    const dashboard = dashboardPage(page)

    await expect(dashboard.ticks).toHaveText([
      "Feb 23",
      "Feb 24",
      "Feb 25",
      "Feb 26",
      "Feb 27",
      "Feb 28",
      "Mar 1",
    ])
    await expect(dashboard.webhookSummary).toHaveText(
      "1 webhook in the last 7 days, in parts of 6 hours."
    )
    await expect(dashboard.parts.first()).toHaveText(/^Feb 22, 12:00\s–\s18:00\s*1$/)
  })

  test("names the sources that received the most, and counts the others together", async ({
    page,
  }) => {
    const sources: Source[] = []
    for (let i = 0; i < 6; i++) {
      sources.push(await createSource(page.request))
    }
    const unknown = randomId()
    // The API orders the sources of a part, the most first. The list counts the whole period.
    await answerActivity(
      page,
      day({
        10: sources.slice(0, 3).map((source, i) => ({ sourceId: source.id, count: 3 - i })),
        22: [
          { sourceId: sources[3]!.id, count: 40 },
          { sourceId: unknown, count: 7 },
          { sourceId: sources[4]!.id, count: 1 },
          { sourceId: sources[5]!.id, count: 1 },
        ],
      })
    )
    await page.goto(PATH)
    const dashboard = dashboardPage(page)

    await expect(dashboard.sources).toHaveText([
      `${sources[3]!.name}40`,
      "Unknown source7",
      `${sources[0]!.name}3`,
      `${sources[1]!.name}2`,
      // Of two with as many, the one whose id comes first: the one that was created first.
      `${sources[2]!.name}1`,
      "2 other sources2",
    ])
    await dashboard.sources.getByRole("link", { name: sources[3]!.name }).click()

    await expect(page).toHaveURL(`/sources/view?id=${sources[3]!.id}`)
    await expect(shell(page).heading).toHaveText(sources[3]!.name)
  })

  test("holds its place while it is on its way", async ({ page }) => {
    let answer = () => {}
    await page.route(
      `**${ACTIVITY}?*`,
      (route) =>
        new Promise<void>((done) => {
          answer = () => void route.fulfill({ json: day() }).then(done)
        })
    )
    await page.goto(PATH)
    const dashboard = dashboardPage(page)

    await expect(dashboard.activityLoading).toBeVisible()
    await expect(dashboard.chosenPeriod).toHaveText("Last 24 hours")
    answer()

    await expect(dashboard.webhookSummary).toBeVisible()
    await expect(dashboard.activityLoading).toHaveCount(0)
  })

  test("stacks what the attempts of each hour came to, and names the results", async ({ page }) => {
    await answerActivity(page, day({}, TRIED))
    await page.goto(PATH)
    const dashboard = dashboardPage(page)

    await expect(dashboard.attemptSummary).toHaveText(
      "13 attempts in the last 24 hours, by the hour."
    )
    await expect(dashboard.legend).toHaveText(/^Succeeded\s*Another status\s*No answer$/)
    await expect(dashboard.segments).toHaveCount(4)
    await expect(dashboard.segmentsOf(0)).toHaveCount(2)
    await expect(dashboard.segmentsOf(1)).toHaveCount(1)
    await expect(dashboard.segmentsOf(2)).toHaveCount(1)
    // The top of a bar has the round corners, which are arcs in its outline, and only the top.
    expect(await dashboard.segmentsOf(2).getAttribute("d")).toContain("A")
    expect(await dashboard.segmentsOf(1).getAttribute("d")).not.toContain("A")
    expect(await dashboard.segmentsOf(0).first().getAttribute("d")).not.toContain("A")
    expect(await dashboard.segmentsOf(0).last().getAttribute("d")).toContain("A")

    await dashboard.segmentsOf(1).hover()

    await expect(dashboard.attemptTooltip).toContainText("Mar 1, 11:00 – 12:00")
    await expect(dashboard.attemptTooltip).toContainText(/Succeeded\s*6/)
    await expect(dashboard.attemptTooltip).toContainText(/Another status\s*2/)
    await expect(dashboard.attemptTooltip).toContainText(/No answer\s*1/)
  })

  test("has the attempts as a table, for those who do not see the chart", async ({ page }) => {
    await answerActivity(page, day({}, TRIED))
    await page.goto(PATH)
    const dashboard = dashboardPage(page)

    const table = dashboard.attempts.getByRole("table", { name: "Delivery attempts by the hour" })
    await expect(table.getByRole("columnheader")).toHaveText([
      "Time",
      "Succeeded",
      "Another status",
      "No answer",
    ])
    await expect(dashboard.attemptParts).toHaveCount(24)
    await expect(dashboard.attemptParts.nth(20)).toHaveText(/^Mar 1, 11:00\s–\s12:00\s*621$/)
    await expect(dashboard.attemptChart).toHaveAttribute("aria-hidden", "true")
  })

  test("says how many attempts succeeded, and what the others came to", async ({ page }) => {
    await answerActivity(page, day({}, TRIED))
    await page.goto(PATH)
    const dashboard = dashboardPage(page)

    await expect(dashboard.rateNumber).toHaveText("76.9%")
    await expect(dashboard.rateSummary).toHaveText("Of the 13 attempts in the last 24 hours.")
    // Each result says what it is in words and with an icon, not by its color alone.
    await expect(dashboard.results).toHaveText([
      "Succeeded10The destination answered with 2xx.",
      "Another status2The destination answered with another status.",
      "No answer1A timeout, a refused connection, or an address that Postfly does not send to.",
    ])
    await expect(dashboard.results.locator("svg")).toHaveCount(3)
  })

  test("draws each result in the color of its icon, in either theme", async ({ page }) => {
    await answerActivity(page, day({}, { 23: { succeeded: 5, otherStatus: 3, noAnswer: 2 } }))
    await page.goto(PATH)
    const dashboard = dashboardPage(page)
    await expect(dashboard.segments).toHaveCount(3)

    const colors = async () => {
      const found: string[] = []
      for (let place = 0; place < 3; place++) {
        const fill = await dashboard
          .segmentsOf(place)
          .evaluate((segment) => getComputedStyle(segment).fill)
        const icon = await dashboard.results
          .nth(place)
          .locator("svg")
          .evaluate((svg) => getComputedStyle(svg).color)
        expect(fill, `the color of result ${place + 1}`).toBe(icon)
        found.push(fill)
      }
      // Three colors of their own, and none is the black of a color that is not there.
      expect(new Set(found).size).toBe(3)
      expect(found).not.toContain("rgb(0, 0, 0)")
      return found
    }
    const light = await colors()

    await page.emulateMedia({ colorScheme: "dark" })
    await expect(page.locator("html")).toHaveClass(/\bdark\b/)

    const dark = await colors()
    expect(dark).not.toEqual(light)
  })

  test("says when nothing came in and nothing was sent", async ({ page }) => {
    await answerActivity(page, day())
    await page.goto(PATH)
    const dashboard = dashboardPage(page)

    await expect(dashboard.webhookSummary).toHaveText(
      "0 webhooks in the last 24 hours, by the hour."
    )
    await expect(dashboard.webhooks).toContainText("No webhook came in.")
    await expect(dashboard.chart).toHaveCount(0)
    await expect(dashboard.parts).toHaveCount(24)
    await expect(dashboard.bySource).toContainText("No source received a webhook.")
    await expect(dashboard.sources).toHaveCount(0)
    await expect(dashboard.attemptSummary).toHaveText(
      "0 attempts in the last 24 hours, by the hour."
    )
    await expect(dashboard.attempts).toContainText("No delivery was attempted.")
    await expect(dashboard.attemptChart).toHaveCount(0)
    await expect(dashboard.attemptParts).toHaveCount(24)
    await expect(dashboard.rate).toContainText("No delivery was attempted.")
    await expect(dashboard.rateNumber).toHaveCount(0)
    await expect(dashboard.results).toHaveCount(0)
  })
})

test.describe("the period of the activity", () => {
  test("is chosen, kept in the address, and not a step back", async ({ page }) => {
    await page.goto("/events")
    await page.goto(PATH)
    const dashboard = dashboardPage(page)
    await expect(dashboard.webhookSummary).toContainText("in the last 24 hours, by the hour.")
    const asked = activityQueries(page)

    await chooseFrom(page, dashboard.period, "Last 7 days")

    await expect(page).toHaveURL(`${PATH}?period=7d`)
    await expect(dashboard.chosenPeriod).toHaveText("Last 7 days")
    await expect(dashboard.webhookSummary).toContainText("in the last 7 days, in parts of 6 hours.")
    await expect(dashboard.parts).toHaveCount(28)
    expect(asked.map((query) => query.get("period"))).toEqual(["7d"])

    await chooseFrom(page, dashboard.period, "Last 30 days")

    await expect(page).toHaveURL(`${PATH}?period=30d`)
    await expect(dashboard.webhookSummary).toContainText("in the last 30 days, by the day.")

    await chooseFrom(page, dashboard.period, "Last 24 hours")

    // The first period is no part of the address.
    await expect(page).toHaveURL(PATH)
    await expect(dashboard.webhookSummary).toContainText("in the last 24 hours, by the hour.")
    await page.goBack()

    await expect(page).toHaveURL("/events")
  })

  test("is the one that the address names", async ({ page }) => {
    const asked = activityQueries(page)
    await page.goto(`${PATH}?period=30d`)
    const dashboard = dashboardPage(page)

    await expect(dashboard.chosenPeriod).toHaveText("Last 30 days")
    await expect(dashboard.webhookSummary).toContainText("in the last 30 days, by the day.")
    await expect(dashboard.parts).toHaveCount(30)
    expect(asked.map((query) => query.get("period"))).toEqual(["30d"])
  })

  test("is the first one when the address names one that the page does not know", async ({
    page,
  }) => {
    const asked = activityQueries(page)
    await page.goto(`${PATH}?period=1y`)
    const dashboard = dashboardPage(page)

    await expect(dashboard.chosenPeriod).toHaveText("Last 24 hours")
    await expect(dashboard.webhookSummary).toContainText("in the last 24 hours, by the hour.")
    expect(asked.map((query) => query.get("period"))).toEqual(["24h"])
  })
})

test.describe("the activity in a time zone of half hours", () => {
  test.use({ timezoneId: "Asia/Kolkata" })

  test("is cut into the hours of the browser", async ({ page }) => {
    const asked = activityQueries(page)
    await page.goto(PATH)
    const dashboard = dashboardPage(page)

    // Chromium calls the zone by its older name, Asia/Calcutta. The page says what it is told.
    const zone = await page.evaluate(() => Intl.DateTimeFormat().resolvedOptions().timeZone)
    expect(["Asia/Kolkata", "Asia/Calcutta"]).toContain(zone)
    await expect(dashboard.activity).toContainText(`${zone}, the time zone of this browser.`)
    await expect(dashboard.parts).toHaveCount(24)
    expect(asked.map((query) => query.get("timeZone"))).toEqual([zone])
    // Whole hours in Kolkata, which are half hours in UTC.
    // The hour that ends at midnight is written with both of its days.
    for (const part of await dashboard.parts.locator("th").allTextContents()) {
      expect(part.match(/\d\d:\d\d/g), part).toEqual([
        expect.stringMatching(/:00$/),
        expect.stringMatching(/:00$/),
      ])
    }
  })
})

test.describe("the activity, asked again", () => {
  test("is asked for every 30 seconds", async ({ page }) => {
    await page.clock.install()
    await page.goto(PATH)
    const dashboard = dashboardPage(page)
    await expect(dashboard.webhookSummary).toBeVisible()
    const asked = activityQueries(page)
    const source = await createSource(page.request)
    await sendWebhook(page.request, source)
    const total = await webhooksOfTheDay(page)

    await page.clock.fastForward(20_000)
    expect(asked).toHaveLength(0)
    // A request that is on its way when the clock moves is not sent a second time.
    await expect(async () => {
      await page.clock.fastForward(10_000)
      expect(asked.length).toBeGreaterThan(0)
    }).toPass({ timeout: 5_000 })

    await expect(dashboard.webhookSummary).toContainText(`${total.toLocaleString("en-US")} webhook`)
  })

  test("shows the words of the API when it refuses it, and does not ask again", async ({
    page,
  }) => {
    await page.clock.install()
    const asked = requestsTo(page, ACTIVITY)
    await refuse(page, `**${ACTIVITY}?*`, "GET", "The activity is refused for the test.")
    await page.goto(PATH)
    const dashboard = dashboardPage(page)

    await expect(dashboard.activityProblem).toHaveText("The activity is refused for the test.")
    await expect(dashboard.activityProblem.getByRole("button", { name: "Try again" })).toHaveCount(
      0
    )
    await page.clock.fastForward(60_000)
    await comeBack(page)
    await page.clock.fastForward(60_000)
    expect(asked).toHaveLength(1)
    // The period can still be chosen: another one is another question.
    await expect(dashboard.period).toBeEnabled()
    // The deliveries of right now are another question too.
    await expect(dashboard.numbers).toHaveCount(4)
  })

  test("says when it could not be loaded, and tries again", async ({ page }) => {
    await page.route(`**${ACTIVITY}?*`, (route) => route.abort())
    await page.goto(PATH)
    const dashboard = dashboardPage(page)

    await expect(dashboard.activityProblem).toContainText(UNREACHABLE, { timeout: 15_000 })

    await page.unroute(`**${ACTIVITY}?*`)
    await dashboard.activityProblem.getByRole("button", { name: "Try again" }).click()

    await expect(dashboard.webhookSummary).toBeVisible({ timeout: 2_000 })
    await expect(dashboard.activityProblem).toHaveCount(0)
  })
})

test.describe("the activity on a phone", () => {
  test.use({ timezoneId: "Europe/Berlin" })

  test("fits its width, also with long names and large numbers", async ({ page }) => {
    const long = await createSource(page.request, {
      name: unique("A source with a long name ".repeat(3).trim()),
    })
    await answerActivity(
      page,
      day(
        {
          23: [
            { sourceId: long.id, count: 1_234_567 },
            { sourceId: randomId(), count: 1_234_567 },
          ],
        },
        { 23: { succeeded: 1_234_567, otherStatus: 1_234_567, noAnswer: 1_234_567 } }
      )
    )
    await page.setViewportSize(SMALL_PHONE)
    await page.goto(PATH)
    const dashboard = dashboardPage(page)

    await expect(dashboard.sources.first()).toContainText("1,234,567")
    await expect(dashboard.bars).toHaveCount(1)
    await expect(dashboard.segments).toHaveCount(3)
    await expect(dashboard.results.first()).toContainText("1,234,567")
    expect(await scrollsSideways(page)).toBe(false)
  })
})
