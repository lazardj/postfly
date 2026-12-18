import { type APIRequestContext, expect, type Page, test } from "@playwright/test"

import { ADMIN, send, signIn } from "./support/admin"
import { authPage, holdBack } from "./support/auth"
import {
  createConnection,
  createDestination,
  createSource,
  deliveryStates,
  sendWebhook,
  signatureOf,
  type Source,
  startDestination,
  unique,
} from "./support/data"
import { contrastOf, eventList, listRequests } from "./support/events"
import { atRest, shell } from "./support/shell"

const STATES = ["Failed", "Retrying", "In flight", "Pending", "Succeeded", "Filtered"]
const SECRET = "e2e-signing-secret-4hT9"

/** What the tests of this file look at. It is made once, through the API, and left there. */
interface Stage {
  /** A source with three events and no connection. */
  plain: Source
  plainEvents: string[]
  /** A source that checks a signature, with one event. */
  signed: Source
  signedEvent: string
  /** A source that knows a webhook by a header, with one event. */
  keyed: Source
  keyedEvent: string
  key: string
  /** A source with more events than fit on a page. */
  many: Source
  manyEvents: string[]
  /** A source without events. */
  quiet: Source
}

let stage: Stage

test.beforeAll(async ({ playwright, baseURL }) => {
  const request = await playwright.request.newContext({ baseURL })
  await send(request, "POST", "/api/auth/login", ADMIN)

  const plain = await createSource(request)
  const plainEvents = []
  for (const body of ['{"n":1}', '{"n":22}', '{"n":333,"more":"of it"}']) {
    plainEvents.push(await sendWebhook(request, plain, body))
  }

  const signed = await createSource(request, {
    verifier: "hmac",
    verifierConfig: { header: "X-Signature" },
    secret: SECRET,
  })
  const body = '{"signed":true}'
  const signedEvent = await sendWebhook(request, signed, body, {
    "X-Signature": signatureOf(SECRET, body),
  })

  const keyed = await createSource(request, { dedupeMode: "header", dedupeHeader: "X-Request-Id" })
  const key = unique("order")
  const keyedEvent = await sendWebhook(request, keyed, "{}", { "X-Request-Id": key })
  await sendWebhook(request, keyed, "{}", { "X-Request-Id": unique("order") })

  const many = await createSource(request)
  const manyEvents = []
  for (let n = 0; n < 55; n++) {
    manyEvents.push(await sendWebhook(request, many))
  }

  const quiet = await createSource(request)
  stage = {
    plain,
    plainEvents,
    signed,
    signedEvent,
    keyed,
    keyedEvent,
    key,
    many,
    manyEvents,
    quiet,
  }
  await request.dispose()
})

const newestFirst = (ids: string[]) => [...ids].reverse()

test.describe("the list of events", () => {
  test.beforeEach(async ({ page }) => {
    await signIn(page)
  })

  test("shows the events of a source, the newest first", async ({ page }) => {
    await page.goto(`/events?source=${stage.plain.id}`)
    const list = eventList(page)

    await expect(list.rows).toHaveCount(3)
    expect(await list.ids()).toEqual(newestFirst(stage.plainEvents))
    await expect(list.table.getByRole("columnheader").filter({ visible: true })).toHaveText([
      "Received",
      "Source",
      "Event",
      "Verification",
      "Deliveries",
      "Size",
    ])
    await expect(shell(page).heading).toHaveText("Events")
    await expect(page).toHaveTitle("Events · Postfly")
  })

  test("shows of an event what the API says of it", async ({ page }) => {
    const [, , newest = ""] = stage.plainEvents
    const event = await (await page.request.get(`/api/events/${newest}`)).json()
    await page.goto(`/events?source=${stage.plain.id}`)
    const row = eventList(page).row(newest)

    // The time, as a time for the browser too, with the seconds on the screen.
    const time = row.locator("time")
    await expect(time).toHaveAttribute("datetime", event.receivedAt)
    // The day and the time, and no year for an event of this year.
    await expect(time).toHaveText(/^[A-Z][a-z]{2} \d{1,2}, \d{2}:\d{2}:\d{2}$/)
    await expect(row).toContainText(stage.plain.name)
    // A short id on the screen, and the whole one behind it.
    await expect(row.locator("code")).toHaveText(`${newest.slice(0, 8)}…${newest.slice(-4)}`)
    await expect(row.locator("code")).toHaveAttribute("title", newest)
    await expect(row).toContainText("Not verified")
    await expect(row).toContainText("No deliveries")
    await expect(row).toContainText("24 B")
    expect(event.bodySize).toBe(24)
  })

  test("names the source of an event once it knows the sources", async ({ page }) => {
    const letGo = await holdBack(page, "**/api/sources")
    await page.goto(`/events?source=${stage.plain.id}`)
    const list = eventList(page)
    await expect(list.rows).toHaveCount(3)
    const source = list.rows.first().locator("td").nth(1)

    // Neither a name nor "unknown" while the names are on their way.
    await expect(source).toHaveText("…")
    await expect(list.chosen(list.source)).toHaveText("…")

    letGo()

    await expect(source).toHaveText(stage.plain.name)
    await expect(list.chosen(list.source)).toHaveText(stage.plain.name)
  })

  test("calls a source unknown that the list of sources does not have", async ({ page }) => {
    await page.route("**/api/sources", (route) => route.fulfill({ json: { items: [] } }))
    await page.goto(`/events?source=${stage.plain.id}`)
    const list = eventList(page)
    await expect(list.rows).toHaveCount(3)
    const source = list.rows.first().locator("td").nth(1)

    await expect(source).toHaveText("Unknown source")
    // With its id behind it, for whoever wants to know.
    await expect(source.locator("span")).toHaveAttribute("title", stage.plain.id)
    await expect(list.chosen(list.source)).toHaveText("Unknown source")
  })

  test("marks an event whose signature its source checked", async ({ page }) => {
    await page.goto(`/events?source=${stage.signed.id}`)
    const row = eventList(page).row(stage.signedEvent)

    await expect(row).toContainText("Verified")
    await expect(row).not.toContainText("Not verified")
  })

  test("says what became of each delivery of an event, with an icon, words and a color", async ({
    page,
  }) => {
    const request = page.request
    const hook = await startDestination()
    try {
      const busy = await createSource(request)
      const calm = await createSource(request)
      const once = { retryPolicy: { maxAttempts: 1 } }
      const to = (path: "/ok" | "/fail" | "/hold", more = {}) =>
        createDestination(request, hook.url(path), more)
      await createConnection(request, busy, await to("/ok"))
      await createConnection(request, busy, await to("/fail"), once)
      await createConnection(request, busy, await to("/fail"), {
        retryPolicy: { maxAttempts: 3, schedule: ["1h"] },
      })
      await createConnection(request, busy, await to("/hold", { timeoutMs: 60_000 }), once)
      await createConnection(request, busy, await to("/ok", { paused: true }))
      await createConnection(request, busy, await to("/ok"), {
        filterRules: [{ path: "$.type", op: "eq", value: "never" }],
      })
      await createConnection(request, calm, await to("/ok"))
      const busyEvent = await sendWebhook(request, busy, '{"type":"order"}')
      const calmEvent = await sendWebhook(request, calm)
      await expect
        .poll(() => deliveryStates(request, busyEvent), { timeout: 20_000 })
        .toEqual(["FAILED", "FILTERED", "IN_FLIGHT", "PENDING", "RETRYING", "SUCCEEDED"])
      await expect.poll(() => deliveryStates(request, calmEvent)).toEqual(["SUCCEEDED"])

      await page.emulateMedia({ colorScheme: "light" })
      await page.goto(`/events?source=${busy.id}`)
      const list = eventList(page)
      const badges = list.badges(list.row(busyEvent))

      // The worst first. What succeeded is held against what was to be sent: 5, not 6.
      await expect(badges).toHaveText([
        "1 failed",
        "1 retrying",
        "1 in flight",
        "1 pending",
        "1/5 succeeded",
        "1 filtered",
      ])
      await expect(badges.locator("svg")).toHaveCount(6)
      expect(await badges.evaluateAll((all) => all.map((each) => each.dataset.state))).toEqual([
        "FAILED",
        "RETRYING",
        "IN_FLIGHT",
        "PENDING",
        "SUCCEEDED",
        "FILTERED",
      ])
      // A color for each state, and one for the two that ask for nothing.
      const colors = await badges.evaluateAll((all) =>
        all.map((each) => getComputedStyle(each).color)
      )
      expect(new Set(colors).size).toBe(5)
      expect(colors[3]).toBe(colors[5])
      for (const scheme of ["light", "dark"] as const) {
        await page.emulateMedia({ colorScheme: scheme })
        for (const badge of await badges.all()) {
          const state = await badge.getAttribute("data-state")
          expect(await contrastOf(badge), `${state} in ${scheme}`).toBeGreaterThanOrEqual(4.5)
        }
      }

      // The event is found by each of its states, and one that only succeeded by that alone.
      await page.goto("/events")
      for (const state of STATES) {
        await list.choose(list.state, state)
        await expect(list.chosen(list.state)).toHaveText(state)
        await expect(list.row(busyEvent), state).toBeVisible()
        await expect(list.row(calmEvent)).toHaveCount(state === "Succeeded" ? 1 : 0)
        if (state === "Succeeded") {
          await expect(list.badges(list.row(calmEvent))).toHaveText(["1/1 succeeded"])
        }
      }
    } finally {
      await hook.close()
    }
  })

  test("has gray bars until the list is there", async ({ page }) => {
    const letGo = await holdBack(page, "**/api/events?*")
    await page.goto(`/events?source=${stage.plain.id}`)
    const list = eventList(page)

    await expect(list.loading).toBeVisible()
    await expect(list.table).toHaveCount(0)
    // The filters are there already, and say what the list is going to be narrowed by.
    await expect(list.chosen(list.source)).toHaveText(stage.plain.name)

    letGo()
    await expect(list.rows).toHaveCount(3)
    await expect(list.loading).toHaveCount(0)
  })

  test("says when the list could not be loaded, and tries again", async ({ page }) => {
    await page.route("**/api/events?*", (route) => route.abort())
    await page.goto(`/events?source=${stage.plain.id}`)
    const list = eventList(page)

    await expect(list.problem).toContainText("Postfly could not be reached.", { timeout: 15_000 })
    await expect(list.table).toHaveCount(0)

    await page.unroute("**/api/events?*")
    await list.problem.getByRole("button", { name: "Try again" }).click()

    await expect(list.rows).toHaveCount(3)
    await expect(list.problem).toHaveCount(0)
  })

  test("says that there are no events yet, and where they come from", async ({ page }) => {
    await page.route("**/api/events?*", (route) =>
      route.fulfill({ json: { items: [], nextCursor: null } })
    )
    await page.goto("/events")
    const list = eventList(page)

    await expect(list.nothing).toContainText("No events yet")
    await expect(list.clear).toHaveCount(0)
    await list.nothing.getByRole("link", { name: "Go to sources" }).click()
    await expect(page).toHaveURL(/\/sources$/)
  })

  test("fits a phone, with the table to push sideways", async ({ page }) => {
    await page.goto(`/events?source=${stage.plain.id}`)
    const list = eventList(page)
    await expect(list.rows).toHaveCount(3)
    await expect(list.table.getByRole("columnheader", { name: "Size" })).toBeVisible()

    await page.setViewportSize({ width: 390, height: 844 })

    await expect(list.table.getByRole("columnheader", { name: "Size" })).toBeHidden()
    await expect(list.rows.first().locator("td").last()).toBeHidden()
    const [page_, window_] = await page.evaluate(() => [
      document.documentElement.scrollWidth,
      window.innerWidth,
    ])
    expect(page_).toBeLessThanOrEqual(window_ ?? 0)
    const container = page.locator('[data-slot="table-container"]')
    expect(await container.evaluate((box) => box.scrollWidth > box.clientWidth)).toBe(true)
  })
})

test.describe("the filters of the list", () => {
  test.beforeEach(async ({ page }) => {
    await signIn(page)
  })

  test("narrow it to a source, and say so in the address", async ({ page }) => {
    await page.goto("/events")
    const list = eventList(page)
    await expect(list.rows.first()).toBeVisible()
    await expect(list.chosen(list.source)).toHaveText("All sources")

    await list.choose(list.source, stage.plain.name)

    await expect(page).toHaveURL(`/events?source=${stage.plain.id}`)
    await expect(list.rows).toHaveCount(3)
    expect(await list.ids()).toEqual(newestFirst(stage.plainEvents))
    await expect(list.chosen(list.source)).toHaveText(stage.plain.name)

    await list.choose(list.source, "All sources")

    // Every source again: a full page, and what is on top is not of this source.
    await expect(page).toHaveURL(/\/events$/)
    await expect(list.rows).toHaveCount(50)
    await expect(list.rows.first()).not.toContainText(stage.plain.name)
  })

  test("narrow it to the last while, which moves on with the time", async ({ page }) => {
    await page.clock.install({ time: new Date("2026-12-17T18:42:30Z") })
    const asked = listRequests(page)
    await page.goto("/events")
    const list = eventList(page)
    await expect(list.chosen(list.time)).toHaveText("Any time")
    expect(asked.at(-1)?.has("from")).toBe(false)

    await list.choose(list.time, "Last 15 minutes")

    await expect(page).toHaveURL(/\/events\?range=15m$/)
    await expect.poll(() => asked.at(-1)?.get("from")).toBe("2026-12-17T18:27:00.000Z")
    expect(asked.at(-1)?.has("to")).toBe(false)

    // Half a minute later it is 18:43, and the last 15 minutes start at 18:28.
    await page.clock.fastForward(31_000)
    await expect.poll(() => asked.at(-1)?.get("from")).toBe("2026-12-17T18:28:00.000Z")

    await list.choose(list.time, "Last 7 days")
    await expect(page).toHaveURL(/\/events\?range=7d$/)
    await expect.poll(() => asked.at(-1)?.get("from")).toBe("2026-12-10T18:43:00.000Z")
  })

  test("find an event by its id, by its dedupe key and by the value of a header", async ({
    page,
  }) => {
    await page.goto("/events")
    const list = eventList(page)
    await expect(list.rows.first()).toBeVisible()

    // With the spaces that come along when an id is copied from somewhere.
    await list.search.fill(`  ${stage.signedEvent} `)
    await list.search.press("Enter")

    await expect(page).toHaveURL(`/events?q=${stage.signedEvent}`)
    await expect(list.rows).toHaveCount(1)
    await expect(list.row(stage.signedEvent)).toBeVisible()
    await expect(list.search).toHaveValue(stage.signedEvent)

    await list.search.fill(stage.key)
    await list.search.press("Enter")

    await expect(list.rows).toHaveCount(1)
    await expect(list.row(stage.keyedEvent)).toBeVisible()

    await list.search.fill(signatureOf(SECRET, '{"signed":true}'))
    await list.search.press("Enter")

    await expect(list.rows).toHaveCount(1)
    await expect(list.row(stage.signedEvent)).toBeVisible()
  })

  test("search when Enter is pressed, and not while something is typed", async ({ page }) => {
    await page.goto(`/events?source=${stage.plain.id}`)
    const list = eventList(page)
    await expect(list.rows).toHaveCount(3)
    const asked = listRequests(page)

    await list.search.pressSequentially("nothing has this")

    await expect(page).toHaveURL(`/events?source=${stage.plain.id}`)
    expect(asked.filter((query) => query.has("q"))).toEqual([])
    await expect(list.rows).toHaveCount(3)

    await list.search.press("Enter")

    await expect(list.nothing).toContainText("No events match")
    expect(asked.at(-1)?.get("q")).toBe("nothing has this")
    expect(asked.at(-1)?.get("source")).toBe(stage.plain.id)
  })

  test("are read from the address", async ({ page }) => {
    const asked = listRequests(page)
    await page.goto(`/events?source=${stage.plain.id}&state=FAILED&range=1h&q=a%20b%26c`)
    const list = eventList(page)

    await expect(list.chosen(list.source)).toHaveText(stage.plain.name)
    await expect(list.chosen(list.state)).toHaveText("Failed")
    await expect(list.chosen(list.time)).toHaveText("Last hour")
    await expect(list.search).toHaveValue("a b&c")
    await expect(list.nothing).toContainText("No events match")
    const [first] = asked
    expect(first?.get("source")).toBe(stage.plain.id)
    expect(first?.get("state")).toBe("FAILED")
    expect(first?.get("q")).toBe("a b&c")
    expect(first?.get("limit")).toBe("50")
    expect(first?.has("cursor")).toBe(false)
    // An hour before the minute that it is now.
    const from = Date.parse(first?.get("from") ?? "")
    expect(from % 60_000).toBe(0)
    expect(Math.abs(Date.now() - 3_600_000 - from)).toBeLessThan(61_000)
  })

  test("are all taken away by one button", async ({ page }) => {
    await page.goto(`/events?source=${stage.plain.id}&state=FAILED&range=1h&q=x`)
    const list = eventList(page)
    await expect(list.nothing).toContainText("No events match")

    await list.nothing.getByRole("button", { name: "Clear filters" }).click()

    await expect(page).toHaveURL(/\/events$/)
    await expect(list.rows.first()).toBeVisible()
    await expect(list.chosen(list.source)).toHaveText("All sources")
    await expect(list.chosen(list.state)).toHaveText("Any state")
    await expect(list.chosen(list.time)).toHaveText("Any time")
    await expect(list.search).toHaveValue("")
    await expect(list.clear).toHaveCount(0)

    // The button next to the filters does the same.
    await list.choose(list.state, "Succeeded")
    await list.search.fill("y")
    await list.search.press("Enter")
    await expect(page).toHaveURL(/\/events\?state=SUCCEEDED&q=y$/)
    // Nothing fits, so there are two such buttons now. This is the one of the filters.
    await expect(list.nothing).toContainText("No events match")
    await list.clear.click()

    await expect(page).toHaveURL(/\/events$/)
    await expect(list.chosen(list.state)).toHaveText("Any state")
    await expect(list.search).toHaveValue("")
  })

  test("say that nothing fits them", async ({ page }) => {
    await page.goto(`/events?source=${stage.quiet.id}`)
    const list = eventList(page)

    await expect(list.nothing).toContainText("No events match")
    await expect(list.table).toHaveCount(0)
    await expect(list.pager).toHaveCount(0)
    await expect(list.chosen(list.source)).toHaveText(stage.quiet.name)
  })

  test("name a source that is not there as unknown", async ({ page }) => {
    await page.goto("/events?source=0193a6b2-7c1e-7000-8000-00000000dead")
    const list = eventList(page)

    await expect(list.chosen(list.source)).toHaveText("Unknown source")
    await expect(list.nothing).toContainText("No events match")
  })

  for (const [what, search, message] of [
    ["a state that is none", "state=BROKEN", /state/i],
    ["a source that is no id", "source=not-an-id", /source/i],
    ["a search that is too long", `q=${"x".repeat(501)}`, /500/],
  ] as const) {
    test(`show what the API says about ${what}`, async ({ page }) => {
      const asked = listRequests(page)
      await page.goto(`/events?${search}`)
      const list = eventList(page)

      await expect(list.problem).toContainText(message)
      await expect(list.table).toHaveCount(0)
      // What the API refused is not asked for again, and nothing offers to.
      await expect(list.problem.getByRole("button", { name: "Try again" })).toHaveCount(0)
      expect(asked).toHaveLength(1)

      await list.problem.getByRole("button", { name: "Clear filters" }).click()

      await expect(page).toHaveURL(/\/events$/)
      await expect(list.rows.first()).toBeVisible()
    })
  }

  test("are not asked for again and again once the API has refused them", async ({ page }) => {
    await page.clock.install()
    const asked = listRequests(page)
    await page.goto("/events?state=BROKEN")
    const list = eventList(page)
    await expect(list.problem).toContainText(/state/i)

    await page.clock.fastForward(30_000)
    await page.evaluate(() => window.dispatchEvent(new Event("visibilitychange")))
    await page.clock.fastForward(30_000)

    expect(asked).toHaveLength(1)
    await expect(list.problem).toContainText(/state/i)
  })

  test("can be chosen with the keyboard", async ({ page }) => {
    await page.goto(`/events?source=${stage.plain.id}`)
    const list = eventList(page)
    await expect(list.rows).toHaveCount(3)

    await list.state.focus()
    await page.keyboard.press("Enter")
    await atRest(page.getByRole("listbox"))
    await expect(page.getByRole("option")).toHaveText(["Any state", ...STATES])
    // Down to the first state, from wherever the list starts.
    const marked = page.locator('[role="option"][data-highlighted]')
    await expect(async () => {
      await page.keyboard.press("ArrowDown")
      await expect(marked).toHaveText("Failed", { timeout: 300 })
    }).toPass({ timeout: 3_000 })
    await page.keyboard.press("Enter")

    await expect(page).toHaveURL(`/events?source=${stage.plain.id}&state=FAILED`)
    await expect(list.chosen(list.state)).toHaveText("Failed")
  })

  test("leave the way back as it was", async ({ page }) => {
    await page.goto("/sources")
    await shell(page).item("Events").click()
    const list = eventList(page)
    await expect(list.rows.first()).toBeVisible()

    await list.choose(list.state, "Failed")
    await list.choose(list.time, "Last hour")
    await expect(page).toHaveURL(/\/events\?state=FAILED&range=1h$/)
    await page.goBack()

    await expect(page).toHaveURL(/\/sources$/)
    await expect(shell(page).heading).toHaveText("Sources")
  })
})

test.describe("the pages of the list", () => {
  test.beforeEach(async ({ page }) => {
    await signIn(page)
  })

  test("are not there for a list that fits on one", async ({ page }) => {
    await page.goto(`/events?source=${stage.plain.id}`)
    const list = eventList(page)

    await expect(list.rows).toHaveCount(3)
    await expect(list.pager).toHaveCount(0)
  })

  test("have 50 events each, and stay as they are while events arrive", async ({ page }) => {
    await page.clock.install()
    const asked = listRequests(page)
    await page.goto(`/events?source=${stage.many.id}`)
    const list = eventList(page)
    const sent = newestFirst(stage.manyEvents)

    await expect(list.rows).toHaveCount(50)
    expect(await list.ids()).toEqual(sent.slice(0, 50))
    await expect(list.newer).toBeDisabled()
    await expect(list.older).toBeEnabled()

    await list.older.click()

    await expect(list.rows).toHaveCount(5)
    expect(await list.ids()).toEqual(sent.slice(50))
    await expect(list.older).toBeDisabled()
    await expect(list.newer).toBeEnabled()
    expect(asked.at(-1)?.get("cursor")).toBeTruthy()
    expect(asked.at(-1)?.get("source")).toBe(stage.many.id)
    // The address is that of the list, not of a page of it.
    await expect(page).toHaveURL(`/events?source=${stage.many.id}`)

    // An event arrives. The page of the older ones is asked for again, and is the same.
    const arrived = await sendWebhook(page.request, stage.many)
    const before = asked.length
    await page.clock.fastForward(5_500)
    await expect.poll(() => asked.length).toBeGreaterThan(before)
    await expect(list.rows).toHaveCount(5)
    expect(await list.ids()).toEqual(sent.slice(50))

    await list.newer.click()

    await expect(list.rows).toHaveCount(50)
    expect(await list.ids()).toEqual([arrived, ...sent.slice(0, 49)])
    await expect(list.newer).toBeDisabled()
    expect(asked.at(-1)?.has("cursor")).toBe(false)

    // The event that left the first page for the new one starts the second.
    await list.older.click()
    await expect(list.rows).toHaveCount(6)
    expect(await list.ids()).toEqual(sent.slice(49))
  })

  test("lead back one at a time, and say when an older one is gone", async ({ page }) => {
    // Three events as the API has them, a page each, and a place after them with nothing.
    const real = await (await page.request.get(`/api/events?source=${stage.plain.id}`)).json()
    const [newest, middle, oldest] = real.items
    const pages: Record<string, unknown> = {
      "": { items: [newest], nextCursor: "c1" },
      c1: { items: [middle], nextCursor: "c2" },
      c2: { items: [oldest], nextCursor: "c3" },
      c3: { items: [], nextCursor: null },
    }
    const asked = listRequests(page)
    await page.route("**/api/events?*", (route) => {
      const cursor = new URL(route.request().url()).searchParams.get("cursor") ?? ""
      return route.fulfill({ json: pages[cursor] })
    })
    await page.goto(`/events?source=${stage.plain.id}`)
    const list = eventList(page)
    await expect.poll(list.ids).toEqual([newest.id])

    await list.older.click()
    await expect.poll(list.ids).toEqual([middle.id])
    await list.older.click()
    await expect.poll(list.ids).toEqual([oldest.id])
    expect(asked.at(-1)?.get("cursor")).toBe("c2")

    // One page back, not to the start.
    await list.newer.click()
    await expect.poll(list.ids).toEqual([middle.id])
    expect(asked.at(-1)?.get("cursor")).toBe("c1")
    await list.older.click()
    await expect.poll(list.ids).toEqual([oldest.id])

    // What was after it is gone. That is not "nothing fits the filters".
    await list.older.click()
    await expect(list.nothing).toContainText("No older events")
    await expect(list.table).toHaveCount(0)

    await list.nothing.getByRole("button", { name: "Back to the newest" }).click()

    await expect.poll(list.ids).toEqual([newest.id])
    await expect(list.newer).toBeDisabled()
    expect(asked.at(-1)?.has("cursor")).toBe(false)
  })

  test("keep the rows on the screen until the next ones are there", async ({ page }) => {
    await page.goto(`/events?source=${stage.many.id}`)
    const list = eventList(page)
    await expect(list.rows).toHaveCount(50)
    await expect(list.table).not.toHaveAttribute("aria-busy", "true")
    const first = await list.ids()
    const letGo = await holdBack(page, "**/api/events?*cursor=*")

    await list.older.click()

    // Still the first page, marked as on its way out, and no bars in its place.
    await expect(list.table).toHaveAttribute("aria-busy", "true")
    expect(await list.ids()).toEqual(first)
    await expect(list.loading).toHaveCount(0)
    // Nothing to press twice while the page is on its way.
    await expect(list.older).toBeDisabled()
    await expect(list.newer).toBeDisabled()

    letGo()

    await expect(list.table).not.toHaveAttribute("aria-busy", "true")
    await expect(list.rows).not.toHaveCount(50)
    await expect(list.newer).toBeEnabled()
  })

  test("start at the newest events again when a filter changes", async ({ page }) => {
    const asked = listRequests(page)
    await page.goto(`/events?source=${stage.many.id}`)
    const list = eventList(page)
    await expect(list.rows).toHaveCount(50)
    await list.older.click()
    await expect(list.newer).toBeEnabled()
    await expect(list.rows).not.toHaveCount(50)

    await list.choose(list.time, "Last 24 hours")

    await expect(list.rows).toHaveCount(50)
    await expect(list.newer).toBeDisabled()
    expect(asked.at(-1)?.has("cursor")).toBe(false)
    expect(asked.at(-1)?.has("from")).toBe(true)
  })
})

test.describe("the list by itself", () => {
  let source: Source

  test.beforeEach(async ({ page }) => {
    await signIn(page)
    source = await createSource(page.request)
    await sendWebhook(page.request, source)
    await page.clock.install()
  })

  /** Tells the page that its window has the focus again, as a browser does. */
  const comeBack = (page: Page) =>
    page.evaluate(() => window.dispatchEvent(new Event("visibilitychange")))

  const arrive = (request: APIRequestContext) => sendWebhook(request, source)

  test("shows an event that arrives, 5 seconds later at the latest", async ({ page }) => {
    await page.goto(`/events?source=${source.id}`)
    const list = eventList(page)
    await expect(list.rows).toHaveCount(1)
    await expect(list.note("Updates every 5 seconds")).toBeVisible()
    const asked = listRequests(page)

    const arrived = await arrive(page.request)
    await page.clock.fastForward(3_000)

    expect(asked).toHaveLength(0)
    await expect(list.rows).toHaveCount(1)

    await page.clock.fastForward(2_500)

    await expect(list.rows).toHaveCount(2)
    expect((await list.ids())[0]).toBe(arrived)
    expect(asked).toHaveLength(1)

    // And again, 5 seconds after that.
    await arrive(page.request)
    await page.clock.fastForward(5_500)
    await expect(list.rows).toHaveCount(3)
  })

  test("stands still while it is paused, and catches up at once when it goes on", async ({
    page,
  }) => {
    await page.goto(`/events?source=${source.id}`)
    const list = eventList(page)
    await expect(list.rows).toHaveCount(1)

    await list.pause.click()

    await expect(list.note("Paused")).toBeVisible()
    await expect(list.pause).toHaveCount(0)
    const asked = listRequests(page)
    await arrive(page.request)
    await page.clock.fastForward(60_000)
    await comeBack(page)
    await page.clock.fastForward(60_000)
    expect(asked).toHaveLength(0)
    await expect(list.rows).toHaveCount(1)

    await list.resume.click()

    // No wait: the list is asked for when the button is pressed.
    await expect(list.rows).toHaveCount(2, { timeout: 2_000 })
    await expect(list.note("Updates every 5 seconds")).toBeVisible()
    await expect(list.resume).toHaveCount(0)

    await arrive(page.request)
    await page.clock.fastForward(5_500)
    await expect(list.rows).toHaveCount(3)
  })

  test("is asked for again when the window gets the focus back", async ({ page }) => {
    await page.goto(`/events?source=${source.id}`)
    const list = eventList(page)
    await expect(list.rows).toHaveCount(1)
    const asked = listRequests(page)

    await arrive(page.request)
    await comeBack(page)

    await expect(list.rows).toHaveCount(2)
    expect(asked).toHaveLength(1)
  })

  test("says when it is not up to date, and keeps what it has", async ({ page }) => {
    await page.goto(`/events?source=${source.id}`)
    const list = eventList(page)
    await expect(list.rows).toHaveCount(1)

    await page.route("**/api/events?*", (route) => route.abort())
    // The request, and the two that follow one that got no answer, each after a wait.
    await page.clock.fastForward(5_500)
    await page.clock.fastForward(2_000)
    await page.clock.fastForward(4_000)

    await expect(list.note("Not up to date. Postfly could not be reached.")).toBeVisible()
    await expect(list.rows).toHaveCount(1)
    await expect(list.problem).toHaveCount(0)

    await page.unroute("**/api/events?*")
    await arrive(page.request)
    await page.clock.fastForward(5_500)

    await expect(list.rows).toHaveCount(2)
    await expect(list.note("Updates every 5 seconds")).toBeVisible()
  })
})

test.describe("a visitor who is sent to the sign-in page from a narrowed list", () => {
  test("is back at the same list after the sign-in", async ({ page }) => {
    const address = `/events?source=${stage.plain.id}&range=24h`
    await page.goto(address)
    await expect(page).toHaveURL(/\/login\?next=/)

    const form = authPage(page)
    await form.email.fill(ADMIN.email)
    await form.password.fill(ADMIN.password)
    await form.login.click()

    await expect(page).toHaveURL(address)
    const list = eventList(page)
    await expect(list.rows).toHaveCount(3)
    await expect(list.chosen(list.source)).toHaveText(stage.plain.name)
    await expect(list.chosen(list.time)).toHaveText("Last 24 hours")
  })
})
