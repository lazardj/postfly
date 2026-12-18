import { randomUUID } from "node:crypto"
import { readFileSync } from "node:fs"

import { type APIRequestContext, expect, type Page, test } from "@playwright/test"

import { ADMIN, send, signIn } from "./support/admin"
import { authPage, holdBack, requestsTo } from "./support/auth"
import {
  COOKIE_OF_THE_ANSWER,
  createConnection,
  createDestination,
  createSource,
  deliveryStates,
  FAIL_ANSWER,
  OK_ANSWER,
  sendWebhook,
  signatureOf,
  type Source,
  startDestination,
  unique,
} from "./support/data"
import { eventPage, eventRequests } from "./support/event"
import { eventList } from "./support/events"
import { shell } from "./support/shell"

const SECRET = "e2e-signing-secret-7pQ2"
const TOKEN = "secret-token-of-the-sender"
// A number that no parser keeps as it is, and a letter that takes two bytes.
const ORDER =
  '{"type":"order.created","id":12345678901234567890,"items":[{"sku":"A-1","qty":2}],"note":"é"}'
const ORDER_LAID_OUT = [
  "{",
  '  "type": "order.created",',
  '  "id": 12345678901234567890,',
  '  "items": [',
  "    {",
  '      "sku": "A-1",',
  '      "qty": 2',
  "    }",
  "  ],",
  '  "note": "é"',
  "}",
].join("\n")
const A_TIME = /^[A-Z][a-z]{2} \d{1,2}, \d{2}:\d{2}:\d{2}$/

type Hook = Awaited<ReturnType<typeof startDestination>>
type Named = { id: string; name: string }

/** What the tests of this file look at and leave as it is. It is made once, through the API. */
interface Stage {
  /** A source without a connection, with one event. */
  bare: Source
  bareEvent: string
  /** A source with a connection of every kind, and an event that went through them. */
  shop: Source
  order: string
  ok: Named
  failing: Named
  retrying: Named
  paused: Named
  filtered: Named
  slow: Named
  off: Named
  /** An event of a source that checks a signature. */
  signedEvent: string
  /** An event of a source that knows a webhook by a header. */
  keyedEvent: string
  key: string
}

let hook: Hook
let stage: Stage

test.beforeAll(async ({ playwright, baseURL }) => {
  const request = await playwright.request.newContext({ baseURL })
  await send(request, "POST", "/api/auth/login", ADMIN)
  hook = await startDestination()

  const bare = await createSource(request)
  const bareEvent = await sendWebhook(request, bare, '{"n":1}')

  const shop = await createSource(request)
  const once = { retryPolicy: { maxAttempts: 1 } }
  const to = (path: "/ok" | "/fail" | "/hold", more = {}) =>
    createDestination(request, hook.url(path), more)
  const ok = await to("/ok")
  const failing = await to("/fail")
  const retrying = await to("/fail")
  const paused = await to("/ok", { paused: true })
  const filtered = await to("/ok")
  const slow = await to("/hold", { timeoutMs: 100 })
  const off = await to("/ok")
  await createConnection(request, shop, ok, { name: "Orders to billing" })
  await createConnection(request, shop, failing, once)
  await createConnection(request, shop, retrying, {
    retryPolicy: { maxAttempts: 3, schedule: ["1h"] },
  })
  await createConnection(request, shop, paused)
  await createConnection(request, shop, filtered, {
    filterRules: [{ path: "$.type", op: "eq", value: "never" }],
  })
  await createConnection(request, shop, slow, once)
  await createConnection(request, shop, off, { enabled: false })
  const order = await sendWebhook(
    request,
    shop,
    ORDER,
    { Authorization: `Bearer ${TOKEN}`, "X-Shop-Topic": "orders/create" },
    "?shop=acme"
  )
  await expect
    .poll(() => deliveryStates(request, order), { timeout: 20_000 })
    .toEqual(["FAILED", "FAILED", "FILTERED", "PENDING", "RETRYING", "SUCCEEDED"])

  const signed = await createSource(request, {
    verifier: "hmac",
    verifierConfig: { header: "X-Signature" },
    secret: SECRET,
  })
  const signedEvent = await sendWebhook(request, signed, "{}", {
    "X-Signature": signatureOf(SECRET, "{}"),
  })
  const keyed = await createSource(request, { dedupeMode: "header", dedupeHeader: "X-Request-Id" })
  const key = unique("order")
  const keyedEvent = await sendWebhook(request, keyed, "{}", { "X-Request-Id": key })

  stage = {
    bare,
    bareEvent,
    shop,
    order,
    ok,
    failing,
    retrying,
    paused,
    filtered,
    slow,
    off,
    signedEvent,
    keyedEvent,
    key,
  }
  await request.dispose()
})

test.afterAll(async () => {
  await hook.close()
})

const pathOf = (eventId: string) => `/events/view?id=${eventId}`

/** The number that the page gives the delivery to a destination. */
async function numberOf(page: Page, destination: Named) {
  const item = eventPage(page).all.filter({ hasText: destination.name })
  await expect(item).toHaveCount(1)
  return Number((await item.getAttribute("aria-label"))?.replace("Delivery ", ""))
}

/** A source of its own with connections to destinations at these paths, and an event. */
async function eventThrough(
  request: APIRequestContext,
  where: Hook,
  paths: ("/ok" | "/fail" | "/hold")[],
  more: Record<string, unknown> = { retryPolicy: { maxAttempts: 1 } }
) {
  const source = await createSource(request)
  const destinations: Named[] = []
  const connections: { id: string }[] = []
  for (const path of paths) {
    const destination = await createDestination(request, where.url(path))
    destinations.push(destination)
    connections.push(await createConnection(request, source, destination, more))
  }
  const id = await sendWebhook(request, source)
  return { source, destinations, connections, id }
}

const comeBack = (page: Page) =>
  page.evaluate(() => window.dispatchEvent(new Event("visibilitychange")))

/** What is on the clipboard, which all tests share. */
const copied = (page: Page) => page.evaluate(() => navigator.clipboard.readText())

/**
 * Puts something else on the clipboard, so that what a test finds there afterwards is what it
 * copied, and not what the test before it left.
 */
const forget = (page: Page) => page.evaluate(() => navigator.clipboard.writeText("something else"))

test.describe("the page of an event", () => {
  test.beforeEach(async ({ page }) => {
    await signIn(page)
  })

  test("is where the id of an event in the list leads", async ({ page }) => {
    await page.goto(`/events?source=${stage.shop.id}`)
    const list = eventList(page)

    await list.row(stage.order).getByRole("link").click()

    await expect(page).toHaveURL(pathOf(stage.order))
    await expect(shell(page).heading).toHaveText("Event")
    await expect(page).toHaveTitle("Event · Postfly")
    await expect(eventPage(page).id).toHaveText(stage.order)
    // The page belongs to the events: in the sidebar, and in the breadcrumbs with the way back.
    await expect(shell(page).current).toHaveText("Events")
    const short = `${stage.order.slice(0, 8)}…${stage.order.slice(-4)}`
    await expect(shell(page).breadcrumbs.getByRole("listitem")).toHaveText(["Events", short])

    await shell(page).breadcrumbs.getByRole("link", { name: "Events" }).click()

    await expect(page).toHaveURL(/\/events$/)
    await expect(list.rows.first()).toBeVisible()
  })

  test("says what was received", async ({ page }) => {
    const event = await (await page.request.get(`/api/events/${stage.order}`)).json()
    await page.goto(pathOf(stage.order))
    const { fact, id } = eventPage(page)

    await expect(id).toHaveText(stage.order)
    await expect(fact("Received").locator("time")).toHaveAttribute("datetime", event.receivedAt)
    await expect(fact("Received")).toHaveText(A_TIME)
    await expect(fact("Source")).toHaveText(stage.shop.name)
    await expect(fact("Request")).toHaveText(`POST /in/${stage.shop.slug}?shop=acme`)
    await expect(fact("Body")).toHaveText(`application/json, ${Buffer.byteLength(ORDER)} B`)
    await expect(fact("Verification")).toHaveText("Not verified: the source checks no signature.")
    await expect(fact("Dedupe key")).toHaveText("None")
  })

  test("says that the source checked the signature of an event", async ({ page }) => {
    await page.goto(pathOf(stage.signedEvent))

    await expect(eventPage(page).fact("Verification")).toHaveText(
      "Verified: the source checked the signature."
    )
  })

  test("has the key that the source knows an event by", async ({ page }) => {
    await page.goto(pathOf(stage.keyedEvent))

    await expect(eventPage(page).fact("Dedupe key")).toHaveText(stage.key)
  })

  test("has the headers of the request, and not the value of one with a secret", async ({
    page,
  }) => {
    await page.goto(pathOf(stage.order))
    const { header, headers } = eventPage(page)

    await expect(header("X-Shop-Topic")).toHaveText("orders/create")
    await expect(header("Content-Type")).toHaveText("application/json")
    await expect(header("Authorization")).toHaveText("Not shown")
    await expect(headers.getByRole("columnheader")).toHaveText(["Name", "Value"])
    await expect(page.getByRole("main")).not.toContainText(TOKEN)
    expect(await page.content()).not.toContain(TOKEN)
  })

  test("has gray bars until the event is there", async ({ page }) => {
    const letGo = await holdBack(page, `**/api/events/${stage.order}`)
    await page.goto(pathOf(stage.order))
    const { loading, id, replay } = eventPage(page)

    await expect(loading).toBeVisible()
    await expect(id).toHaveCount(0)
    await expect(replay).toHaveCount(0)

    letGo()

    await expect(id).toHaveText(stage.order)
    await expect(loading).toHaveCount(0)
  })

  test("says when the event could not be loaded, and tries again", async ({ page }) => {
    await page.route(`**/api/events/${stage.order}`, (route) => route.abort())
    await page.goto(pathOf(stage.order))
    const { problem, id } = eventPage(page)

    await expect(problem).toContainText("Postfly could not be reached.", { timeout: 15_000 })
    await expect(problem.getByRole("link", { name: "Back to the events" })).toBeVisible()

    await page.unroute(`**/api/events/${stage.order}`)
    await problem.getByRole("button", { name: "Try again" }).click()

    await expect(id).toHaveText(stage.order)
    await expect(problem).toHaveCount(0)
  })

  test("says that there is no such event, in the words of the API, and asks once", async ({
    page,
  }) => {
    await page.clock.install()
    const nobody = randomUUID()
    const asked = eventRequests(page, nobody)
    await page.goto(pathOf(nobody))
    const { problem } = eventPage(page)

    await expect(problem).toContainText("There is no event with this id.")
    await expect(problem.getByRole("button", { name: "Try again" })).toHaveCount(0)
    await page.clock.fastForward(30_000)
    await comeBack(page)
    await page.clock.fastForward(30_000)
    expect(asked).toHaveLength(1)

    await problem.getByRole("link", { name: "Back to the events" }).click()

    await expect(page).toHaveURL(/\/events$/)
  })

  test("shows what the API says about an id that is none", async ({ page }) => {
    const answer = await page.request.get("/api/events/not-an-id")
    const { error } = (await answer.json()) as { error: { message: string } }
    await page.goto("/events/view?id=not-an-id")
    const { problem } = eventPage(page)

    await expect(problem).toContainText(error.message)
    await expect(problem.getByRole("button", { name: "Try again" })).toHaveCount(0)
    await expect(shell(page).breadcrumbs.getByRole("listitem")).toHaveText(["Events", "not-an-id"])
  })

  test("says that an address without an id names no event, and asks nothing", async ({ page }) => {
    const asked: string[] = []
    page.on("request", (request) => {
      if (new URL(request.url()).pathname.startsWith("/api/events")) {
        asked.push(request.url())
      }
    })
    await page.goto("/events/view")
    const { problem } = eventPage(page)

    await expect(problem).toContainText("This address names no event.")
    await expect(shell(page).breadcrumbs.getByRole("listitem")).toHaveText(["Events", "Event"])
    expect(asked).toEqual([])

    await problem.getByRole("link", { name: "Back to the events" }).click()

    await expect(page).toHaveURL(/\/events$/)
  })

  test("fits a phone", async ({ page }) => {
    await page.goto(pathOf(stage.order))
    const event = eventPage(page)
    await event.answer(await numberOf(page, stage.ok)).opener.click()
    await expect(event.pretty).toBeVisible()

    await page.setViewportSize({ width: 390, height: 844 })

    const [whole, window_] = await page.evaluate(() => [
      document.documentElement.scrollWidth,
      window.innerWidth,
    ])
    expect(whole).toBeLessThanOrEqual(window_ ?? 0)
    await expect(event.replay).toBeVisible()
  })
})

test.describe("the body of an event", () => {
  test.use({ permissions: ["clipboard-read", "clipboard-write"] })

  test.beforeEach(async ({ page }) => {
    await signIn(page)
  })

  test("is laid out for reading if it is JSON, and there as it was sent too", async ({ page }) => {
    await page.goto(pathOf(stage.order))
    const event = eventPage(page)

    // Laid out, with every number and every letter as it was sent.
    await expect(event.look("Pretty")).toHaveAttribute("aria-selected", "true")
    expect(await event.pretty.textContent()).toBe(ORDER_LAID_OUT)
    await expect(event.raw).toHaveCount(0)

    await event.look("Raw").click()

    expect(await event.raw.textContent()).toBe(ORDER)
    await expect(event.pretty).toHaveCount(0)

    await event.look("Pretty").click()

    await expect(event.pretty).toBeVisible()
  })

  test("is copied as it is on the screen", async ({ page }) => {
    await page.goto(pathOf(stage.order))
    const event = eventPage(page)
    await expect(event.pretty).toBeVisible()
    await forget(page)

    await event.copyBody.click()

    await expect(event.copyBody).toHaveText("Copied the body")
    expect(await copied(page)).toBe(ORDER_LAID_OUT)

    await event.look("Raw").click()
    await event.copyBody.click()

    expect(await copied(page)).toBe(ORDER)
  })

  test("is saved as a file, byte for byte", async ({ page }) => {
    await page.goto(pathOf(stage.order))
    const event = eventPage(page)
    await expect(event.pretty).toBeVisible()

    const [download] = await Promise.all([page.waitForEvent("download"), event.download.click()])

    expect(download.suggestedFilename()).toBe(`event-${stage.order}.json`)
    expect(readFileSync(await download.path())).toEqual(Buffer.from(ORDER))
    // The page is still the page.
    await expect(event.id).toHaveText(stage.order)
  })

  test("is a text and nothing else, whatever it is called", async ({ page }) => {
    const markup = "<script>window.ran = true</script><img src=x onerror='window.ran = true'>"
    const id = await sendWebhook(page.request, stage.bare, markup, { "Content-Type": "text/html" })
    await page.goto(pathOf(id))
    const event = eventPage(page)

    expect(await event.raw.textContent()).toBe(markup)
    await expect(event.raw.locator("*")).toHaveCount(0)
    expect(await page.evaluate(() => "ran" in window)).toBe(false)
    // One way to look at what is no JSON.
    await expect(event.look("Pretty")).toHaveCount(0)
    await expect(event.look("Raw")).toHaveCount(0)
    await expect(event.fact("Body")).toHaveText(`text/html, ${markup.length} B`)
    await forget(page)

    await event.copyBody.click()

    expect(await copied(page)).toBe(markup)
  })

  test("is not asked for when the event has none", async ({ page }) => {
    const id = await sendWebhook(page.request, stage.bare, "")
    const asked = requestsTo(page, `/api/events/${id}/body`)
    await page.goto(pathOf(id))
    const event = eventPage(page)

    await expect(event.body).toContainText("This event has no body.")
    await expect(event.fact("Body")).toHaveText("application/json, 0 B")
    await expect(event.copyBody).toHaveCount(0)
    await expect(event.download).toHaveCount(0)
    expect(asked).toEqual([])
  })

  test("is there to save, and not shown, when it is no text", async ({ page }) => {
    const picture = Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 0x00, 0xff])
    const id = await sendWebhook(page.request, stage.bare, picture, {
      "Content-Type": "image/png",
    })
    await page.goto(pathOf(id))
    const event = eventPage(page)

    await expect(event.body).toContainText("The body is not text, so it is not shown here.")
    await expect(event.raw).toHaveCount(0)
    await expect(event.copyBody).toHaveCount(0)

    const [download] = await Promise.all([page.waitForEvent("download"), event.download.click()])

    expect(download.suggestedFilename()).toBe(`event-${id}.bin`)
    expect(readFileSync(await download.path())).toEqual(picture)
  })

  test("is there to save, and not loaded, when it is larger than the page shows", async ({
    page,
  }) => {
    const real = await (await page.request.get(`/api/events/${stage.order}`)).json()
    await page.route(`**/api/events/${stage.order}`, (route) =>
      route.fulfill({ json: { ...real, bodySize: 1024 * 1024 + 1 } })
    )
    const asked = requestsTo(page, `/api/events/${stage.order}/body`)
    await page.goto(pathOf(stage.order))
    const event = eventPage(page)

    await expect(event.body).toContainText("The body is too large to show here.")
    await expect(event.download).toHaveAttribute("href", `/api/events/${stage.order}/body`)
    await expect(event.copyBody).toHaveCount(0)
    expect(asked).toEqual([])
  })

  test("is shown up to the size of the largest webhook that Postfly takes", async ({ page }) => {
    const real = await (await page.request.get(`/api/events/${stage.order}`)).json()
    await page.route(`**/api/events/${stage.order}`, (route) =>
      route.fulfill({ json: { ...real, bodySize: 1024 * 1024 } })
    )
    await page.goto(pathOf(stage.order))

    await expect(eventPage(page).pretty).toBeVisible()
  })

  test("says when it could not be loaded, and tries again", async ({ page }) => {
    await page.route(`**/api/events/${stage.order}/body`, (route) => route.abort())
    await page.goto(pathOf(stage.order))
    const event = eventPage(page)
    const problem = event.body.getByRole("alert")

    await expect(problem).toContainText("Postfly could not be reached.", { timeout: 15_000 })
    // The rest of the page is there.
    await expect(event.all).toHaveCount(6)

    await page.unroute(`**/api/events/${stage.order}/body`)
    await problem.getByRole("button", { name: "Try again" }).click()

    await expect(event.pretty).toBeVisible()
  })

  test("says what the API says when it refuses the body, with nothing to try again", async ({
    page,
  }) => {
    await page.route(`**/api/events/${stage.order}/body`, (route) =>
      route.fulfill({
        status: 404,
        json: { error: { code: "not_found", message: "There is no event with this id." } },
      })
    )
    await page.goto(pathOf(stage.order))
    const event = eventPage(page)
    const problem = event.body.getByRole("alert")

    await expect(problem).toHaveText("There is no event with this id.")
    await expect(problem.getByRole("button", { name: "Try again" })).toHaveCount(0)
    await expect(event.all).toHaveCount(6)
  })

  test("is not asked for again while the page follows its event", async ({ page }) => {
    await page.clock.install()
    const asked = requestsTo(page, `/api/events/${stage.order}/body`)
    const followed = eventRequests(page, stage.order)
    await page.goto(pathOf(stage.order))
    await expect(eventPage(page).pretty).toBeVisible()

    // Some looks at the event, 5 seconds apart, and one when the window gets the focus back.
    await expect(async () => {
      await page.clock.fastForward(5_500)
      expect(followed.length).toBeGreaterThan(2)
    }).toPass()
    // A look that is on its way is not started again, so this comes back until one is.
    await expect(async () => {
      const looks = followed.length
      await comeBack(page)
      await expect.poll(() => followed.length, { timeout: 1_000 }).toBeGreaterThan(looks)
    }).toPass()

    expect(asked).toHaveLength(1)
  })
})

test.describe("the id of an event", () => {
  test.use({ permissions: ["clipboard-read", "clipboard-write"] })

  test.beforeEach(async ({ page }) => {
    await signIn(page)
  })

  test("is copied by its button, which says so for a moment", async ({ page }) => {
    await page.clock.install()
    await page.goto(pathOf(stage.bareEvent))
    const { copyId } = eventPage(page)
    await expect(copyId).toHaveText("Copy the id of the event")
    await forget(page)

    await copyId.click()

    await expect(copyId).toHaveText("Copied the id of the event")
    expect(await copied(page)).toBe(stage.bareEvent)

    await page.clock.fastForward(1_500)
    await expect(copyId).toHaveText("Copied the id of the event")
    // Within the second that follows, and not whenever the time of the page gets there.
    await page.clock.fastForward(1_000)
    await expect(copyId).toHaveText("Copy the id of the event", { timeout: 1_000 })
  })

  test("is copied also where the browser has no clipboard for a page, as without HTTPS", async ({
    page,
  }) => {
    await page.goto(pathOf(stage.bareEvent))
    const { copyId } = eventPage(page)
    await expect(copyId).toBeVisible()
    await forget(page)
    await page.evaluate(() => {
      Object.defineProperty(Clipboard.prototype, "writeText", { value: undefined })
    })

    await copyId.click()

    await expect(copyId).toHaveText("Copied the id of the event")
    expect(await copied(page)).toBe(stage.bareEvent)
    // Nothing of the way it was copied is left, and the button is where the keyboard is.
    await expect(page.locator("textarea")).toHaveCount(0)
    await expect(copyId).toBeFocused()
  })

  test("says when the browser lets nothing be copied", async ({ page }) => {
    await page.addInitScript(() => {
      Object.defineProperty(Clipboard.prototype, "writeText", {
        value: () => Promise.reject(new Error("not allowed")),
      })
      document.execCommand = () => false
    })
    await page.goto(pathOf(stage.bareEvent))
    const { copyId, toast } = eventPage(page)

    await copyId.click()

    await expect(toast).toContainText("The browser did not allow copying.")
    // As it is now: a button that said "Copied" would say "Copy" again two seconds later.
    expect(await copyId.textContent()).toBe("Copy the id of the event")
  })
})

test.describe("the deliveries of an event", () => {
  test.beforeEach(async ({ page }) => {
    await signIn(page)
  })

  test("are all there, each with its destination and what became of it", async ({ page }) => {
    const { deliveries } = await (await page.request.get(`/api/events/${stage.order}`)).json()
    await page.goto(pathOf(stage.order))
    const event = eventPage(page)

    await expect(event.all).toHaveCount(6)
    // Numbered from the oldest, each with the moment at which it was stored.
    for (const [index, delivery] of deliveries.entries()) {
      await expect(
        event
          .delivery(index + 1)
          .locator("time")
          .first()
      ).toHaveAttribute("datetime", delivery.createdAt)
    }
    await expect(event.all.locator("> div:first-child > span:first-child")).toHaveText([
      "#1",
      "#2",
      "#3",
      "#4",
      "#5",
      "#6",
    ])
    for (const [destination, state] of [
      [stage.ok, "Succeeded"],
      [stage.failing, "Failed"],
      [stage.retrying, "Retrying"],
      [stage.paused, "Pending"],
      [stage.filtered, "Filtered"],
      [stage.slow, "Failed"],
    ] as const) {
      const number = await numberOf(page, destination)
      await expect(event.state(number), destination.name).toHaveText(state)
      await expect(event.state(number).locator("svg")).toHaveCount(1)
      await expect(event.delivery(number)).toContainText(/Created [A-Z][a-z]{2} \d/)
    }
    // The connection, where it has a name.
    await expect(event.delivery(await numberOf(page, stage.ok))).toContainText(
      "Through Orders to billing."
    )
    await expect(event.delivery(await numberOf(page, stage.failing))).not.toContainText("Through")
    // Nothing went to the connection that is disabled.
    await expect(event.deliveries).not.toContainText(stage.off.name)
  })

  test("have their attempts: when, the status, how long, and the answer", async ({ page }) => {
    await page.goto(pathOf(stage.order))
    const event = eventPage(page)
    const number = await numberOf(page, stage.ok)

    await expect(event.attempts(number)).toHaveCount(1)
    await expect(event.attempts(number)).toContainText("Attempt 1")
    await expect(event.attempts(number)).toContainText("Status 200")
    await expect(event.attempts(number)).toContainText(/Took \d+ ms/)
    await expect(event.attempts(number).locator("time")).toHaveText(A_TIME)
    const answer = event.answer(number)
    await expect(answer.body).toBeHidden()

    await answer.opener.click()

    expect(await answer.body.textContent()).toBe(OK_ANSWER)
    await expect(answer.headers.getByRole("row", { name: /X-Handled-By/i })).toContainText(
      "the destination of the tests"
    )
    // A cookie that the destination sets is none of the admin's business.
    await expect(answer.headers.getByRole("row", { name: /Set-Cookie/i })).toContainText(
      "Not shown"
    )
    expect(await page.content()).not.toContain(COOKIE_OF_THE_ANSWER)
  })

  test("say what the destination answered to an attempt that failed", async ({ page }) => {
    await page.goto(pathOf(stage.order))
    const event = eventPage(page)
    const number = await numberOf(page, stage.failing)

    await expect(event.attempts(number)).toContainText("Status 500")
    await event.answer(number).opener.click()

    expect(await event.answer(number).body.textContent()).toBe(FAIL_ANSWER)
  })

  test("say why an attempt got no answer", async ({ page }) => {
    await page.goto(pathOf(stage.order))
    const event = eventPage(page)
    const number = await numberOf(page, stage.slow)

    await expect(event.attempts(number)).toContainText("No answer")
    await expect(event.attempts(number)).toContainText(
      "The destination did not answer within 100 ms."
    )
    await expect(event.attempts(number)).not.toContainText("Status")
    // Nothing to open where nothing was answered, and the words are there once.
    await expect(event.delivery(number).locator("summary")).toHaveCount(0)
    await expect(event.delivery(number).getByText("did not answer within")).toHaveCount(1)
  })

  test("say what is going to happen to one that is not at an end", async ({ page }) => {
    const { deliveries } = await (await page.request.get(`/api/events/${stage.order}`)).json()
    const next = deliveries.find((each: { state: string }) => each.state === "RETRYING")
    await page.goto(pathOf(stage.order))
    const event = eventPage(page)

    const retrying = event.delivery(await numberOf(page, stage.retrying))
    await expect(retrying).toContainText("Next attempt:")
    await expect(retrying.locator(`time[datetime="${next.nextAttemptAt}"]`)).toHaveText(A_TIME)
    await expect(event.delivery(await numberOf(page, stage.paused))).toContainText(
      "The destination is paused. Nothing is sent to it until it is resumed."
    )
    const filtered = event.delivery(await numberOf(page, stage.filtered))
    await expect(filtered).toContainText(
      "Not sent: the filter rules of the connection keep this event out."
    )
    await expect(event.attempts(await numberOf(page, stage.filtered))).toHaveCount(0)
  })

  test("say what went wrong when none of their attempts says it", async ({ page }) => {
    // An attempt that was cut off has no result, so Postfly leaves its words at the delivery.
    const cutOff =
      "The attempt was cut off: Postfly stopped or failed before it could store a result." +
      " The destination may have received the request."
    const real = await (await page.request.get(`/api/events/${stage.order}`)).json()
    const deliveries = real.deliveries.map((delivery: { state: string }) =>
      delivery.state === "RETRYING" ? { ...delivery, lastError: cutOff } : delivery
    )
    await page.route(`**/api/events/${stage.order}`, (route) =>
      route.fulfill({ json: { ...real, deliveries } })
    )
    await page.goto(pathOf(stage.order))
    const event = eventPage(page)
    const number = await numberOf(page, stage.retrying)

    await expect(event.delivery(number).getByText(cutOff)).toHaveCount(1)
    await expect(event.attempts(number)).not.toContainText("cut off")
    // And only there.
    await expect(event.deliveries.getByText(cutOff)).toHaveCount(1)
  })

  test("are none for an event that no connection took", async ({ page }) => {
    await page.goto(pathOf(stage.bareEvent))
    const event = eventPage(page)

    await expect(event.deliveries).toContainText(
      "No deliveries. The source had no enabled connection when the event arrived."
    )
    await expect(event.all).toHaveCount(0)
  })

  test("are followed until they are at an end, and no longer", async ({ page }) => {
    const request = page.request
    const own = await startDestination()
    try {
      const source = await createSource(request)
      const destination = await createDestination(request, own.url("/hold"), {
        paused: true,
        timeoutMs: 60_000,
      })
      await createConnection(request, source, destination, { retryPolicy: { maxAttempts: 1 } })
      const id = await sendWebhook(request, source)
      await page.clock.install()
      const asked = eventRequests(page, id)
      await page.goto(pathOf(id))
      const event = eventPage(page)
      await expect(event.state(1)).toHaveText("Pending")
      await expect(event.delivery(1)).toContainText("The destination is paused.")
      expect(asked).toHaveLength(1)

      // Nothing new within 5 seconds, and the next look after them.
      await send(request, "POST", `/api/destinations/${destination.id}/resume`)
      await expect.poll(() => deliveryStates(request, id)).toEqual(["IN_FLIGHT"])
      await page.clock.fastForward(3_000)
      expect(asked).toHaveLength(1)
      await page.clock.fastForward(2_500)

      await expect(event.state(1)).toHaveText("In flight")
      await expect(event.delivery(1)).toContainText("Being sent now.")
      await expect(event.delivery(1)).not.toContainText("paused")

      // The destination goes away in the middle of the attempt.
      await own.close()
      await expect.poll(() => deliveryStates(request, id)).toEqual(["FAILED"])
      await page.clock.fastForward(5_500)

      await expect(event.state(1)).toHaveText("Failed")
      await expect(event.attempts(1)).toContainText("No answer")
      await expect(event.retry(1)).toBeVisible()

      // At an end: nothing changes by itself any more.
      const looks = asked.length
      await page.clock.fastForward(60_000)
      expect(asked).toHaveLength(looks)
    } finally {
      await own.close()
    }
  })

  test("are not asked for again and again when all are at an end", async ({ page }) => {
    await page.clock.install()
    const asked = eventRequests(page, stage.bareEvent)
    await page.goto(pathOf(stage.bareEvent))
    await expect(eventPage(page).id).toHaveText(stage.bareEvent)

    await page.clock.fastForward(60_000)

    expect(asked).toHaveLength(1)
  })

  test("are asked for again when the window gets the focus back", async ({ page }) => {
    const asked = eventRequests(page, stage.bareEvent)
    await page.goto(pathOf(stage.bareEvent))
    await expect(eventPage(page).id).toHaveText(stage.bareEvent)

    await comeBack(page)

    await expect.poll(() => asked.length).toBe(2)
  })

  test("are not asked for again once the API refuses, and stay on the screen", async ({ page }) => {
    await page.clock.install()
    const asked = eventRequests(page, stage.order)
    await page.goto(pathOf(stage.order))
    const event = eventPage(page)
    await expect(event.all).toHaveCount(6)

    // Somebody deletes the source, and the event with it.
    await page.route(`**/api/events/${stage.order}`, (route) =>
      route.fulfill({
        status: 404,
        json: { error: { code: "not_found", message: "There is no event with this id." } },
      })
    )
    await expect(async () => {
      await page.clock.fastForward(5_500)
      await expect(event.stale).toBeVisible({ timeout: 500 })
    }).toPass()

    await expect(event.stale).toHaveText("Not up to date. There is no event with this id.")
    await expect(event.all).toHaveCount(6)
    const looks = asked.length
    await page.clock.fastForward(30_000)
    await comeBack(page)
    await page.clock.fastForward(30_000)
    expect(asked).toHaveLength(looks)
  })

  test("say that their destination was paused meanwhile", async ({ page }) => {
    const request = page.request
    const { id, destinations } = await eventThrough(request, hook, ["/fail"], {
      retryPolicy: { maxAttempts: 3, schedule: ["1h"] },
    })
    await expect.poll(() => deliveryStates(request, id)).toEqual(["RETRYING"])
    await page.clock.install()
    await page.goto(pathOf(id))
    const event = eventPage(page)
    await expect(event.delivery(1)).toContainText("Next attempt:")

    await send(request, "POST", `/api/destinations/${destinations[0]?.id}/pause`)

    // The page follows the destinations for as long as it follows the event.
    await expect(async () => {
      await page.clock.fastForward(5_500)
      await expect(event.delivery(1)).toContainText("The destination is paused.", {
        timeout: 500,
      })
    }).toPass()
    await expect(event.delivery(1)).not.toContainText("Next attempt:")
  })

  test("stay on the screen when a look at them fails, with a note", async ({ page }) => {
    await page.clock.install()
    await page.goto(pathOf(stage.order))
    const event = eventPage(page)
    await expect(event.all).toHaveCount(6)

    await page.route(`**/api/events/${stage.order}`, (route) => route.abort())
    // The look, and the two that follow one that got no answer, each after a wait.
    await expect(async () => {
      await page.clock.fastForward(5_500)
      await expect(event.stale).toBeVisible({ timeout: 500 })
    }).toPass()

    await expect(event.stale).toContainText("Not up to date. Postfly could not be reached.")
    await expect(event.all).toHaveCount(6)
    await expect(event.problem).toHaveCount(0)

    await page.unroute(`**/api/events/${stage.order}`)
    await expect(async () => {
      await page.clock.fastForward(5_500)
      await expect(event.stale).toHaveCount(0, { timeout: 500 })
    }).toPass()
    await expect(event.all).toHaveCount(6)
  })
})

test.describe("a replay", () => {
  test.beforeEach(async ({ page }) => {
    await signIn(page)
  })

  test("asks through which connections, with every enabled one in", async ({ page }) => {
    const sent = requestsTo(page, `/api/events/${stage.order}/replay`)
    await page.goto(pathOf(stage.order))
    const event = eventPage(page)

    await event.replay.click()

    await expect(event.dialog).toBeVisible()
    await expect(event.dialog.getByRole("checkbox")).toHaveCount(7)
    await expect(event.connection(`Orders to billing, to ${stage.ok.name}`)).toBeChecked()
    for (const destination of [stage.failing, stage.retrying, stage.paused, stage.filtered]) {
      await expect(event.connection(destination.name)).toBeChecked()
    }
    // The one that is disabled is there, and not to choose.
    const off = event.connection(new RegExp(stage.off.name))
    await expect(off).not.toBeChecked()
    await expect(off).toBeDisabled()
    await expect(event.dialog.locator("label", { hasText: stage.off.name })).toContainText(
      "Disabled"
    )

    await event.cancel.click()

    await expect(event.dialog).toHaveCount(0)
    await expect(event.replay).toBeFocused()
    expect(sent).toEqual([])
    await expect(event.all).toHaveCount(6)
  })

  test("sends the event again through every enabled connection", async ({ page }) => {
    const request = page.request
    const source = await createSource(request)
    const first = await createDestination(request, hook.url("/ok"))
    const second = await createDestination(request, hook.url("/ok"))
    const kept = await createDestination(request, hook.url("/ok"))
    const one = await createConnection(request, source, first)
    const two = await createConnection(request, source, second)
    const three = await createConnection(request, source, kept, {
      filterRules: [{ path: "$.type", op: "eq", value: "never" }],
    })
    // And one that is disabled: the API refuses a replay that names it.
    const off = await createDestination(request, hook.url("/ok"))
    await createConnection(request, source, off, { enabled: false })
    const id = await sendWebhook(request, source)
    await expect
      .poll(() => deliveryStates(request, id))
      .toEqual(["FILTERED", "SUCCEEDED", "SUCCEEDED"])
    const before = hook.asked("/ok")
    const sent = requestsTo(page, `/api/events/${id}/replay`)
    await page.goto(pathOf(id))
    const event = eventPage(page)
    await expect(event.all).toHaveCount(3)

    await event.replay.click()
    await event.confirm.click()

    await expect(event.toast).toHaveText(
      "2 deliveries are on the way. 1 connection keeps the event out with filter rules."
    )
    await expect(event.dialog).toHaveCount(0)
    expect(sent).toHaveLength(1)
    expect(JSON.parse(sent[0]?.body ?? "")).toEqual({ connectionIds: [one.id, two.id, three.id] })
    // What was sent before stays, and what is sent now says what it repeats.
    await expect(event.all).toHaveCount(6)
    for (const destination of [first, second, kept]) {
      const both = event.all.filter({ hasText: destination.name })
      await expect(both).toHaveCount(2)
      const was = (await both.first().getAttribute("aria-label"))?.replace("Delivery ", "")
      await expect(both.first()).toContainText(/Sent again as #[456]/)
      await expect(both.last()).toContainText(`Replay of #${was}`)
    }
    // The page follows them to their end, and the destination got them.
    await expect(event.deliveries.locator('[data-state="SUCCEEDED"]')).toHaveCount(4, {
      timeout: 20_000,
    })
    await expect(event.deliveries.locator('[data-state="FILTERED"]')).toHaveCount(2)
    expect(hook.asked("/ok")).toBe(before + 2)
  })

  test("goes through the connections that stay chosen, and no others", async ({ page }) => {
    const { id, destinations, connections } = await eventThrough(page.request, hook, ["/ok", "/ok"])
    const [first, second] = destinations as [Named, Named]
    await expect.poll(() => deliveryStates(page.request, id)).toEqual(["SUCCEEDED", "SUCCEEDED"])
    const sent = requestsTo(page, `/api/events/${id}/replay`)
    await page.goto(pathOf(id))
    const event = eventPage(page)

    await event.replay.click()
    await event.connection(first.name).uncheck()
    await expect(event.connection(first.name)).not.toBeChecked()
    await event.confirm.click()

    await expect(event.toast).toHaveText("1 delivery is on the way.")
    expect(JSON.parse(sent[0]?.body ?? "")).toEqual({ connectionIds: [connections[1]?.id] })
    await expect(event.all).toHaveCount(3)
    await expect(event.all.filter({ hasText: second.name })).toHaveCount(2)
    await expect(event.all.filter({ hasText: first.name })).toHaveCount(1)

    // The next question starts with every connection in again.
    await event.replay.click()
    await expect(event.connection(first.name)).toBeChecked()
  })

  test("has nothing to send while no connection is chosen", async ({ page }) => {
    const { id, destinations } = await eventThrough(page.request, hook, ["/ok", "/ok"])
    const [first, second] = destinations as [Named, Named]
    await page.goto(pathOf(id))
    const event = eventPage(page)
    await event.replay.click()
    await expect(event.confirm).toBeEnabled()

    await event.connection(first.name).uncheck()
    await expect(event.confirm).toBeEnabled()
    await event.connection(second.name).uncheck()

    await expect(event.confirm).toBeDisabled()

    await event.connection(second.name).check()

    await expect(event.confirm).toBeEnabled()
  })

  test("says that there is nowhere to send to when the source has no enabled connection", async ({
    page,
  }) => {
    const sent = requestsTo(page, `/api/events/${stage.bareEvent}/replay`)
    await page.goto(pathOf(stage.bareEvent))
    const event = eventPage(page)

    await event.replay.click()

    await expect(event.dialog).toContainText(
      "The source of this event has no enabled connection, so there is nowhere to send the event."
    )
    await expect(event.dialog.getByRole("checkbox")).toHaveCount(0)
    await expect(event.confirm).toBeDisabled()
    expect(sent).toEqual([])

    await event.dialog.getByRole("link", { name: "Connections" }).click()

    await expect(page).toHaveURL(/\/connections$/)
  })

  test("says that there is nowhere to send to when every connection is disabled", async ({
    page,
  }) => {
    const request = page.request
    const source = await createSource(request)
    const destination = await createDestination(request, hook.url("/ok"))
    await createConnection(request, source, destination, { enabled: false })
    const id = await sendWebhook(request, source)
    await page.goto(pathOf(id))
    const event = eventPage(page)

    await event.replay.click()

    await expect(event.dialog).toContainText(
      "The source of this event has no enabled connection, so there is nowhere to send the event."
    )
    await expect(event.dialog.getByRole("checkbox")).toHaveCount(0)
    await expect(event.confirm).toBeDisabled()
  })

  test("shows what the API says about it, and stays open", async ({ page }) => {
    const { id, destinations, connections } = await eventThrough(page.request, hook, ["/ok", "/ok"])
    const [, second] = destinations as [Named, Named]
    await expect.poll(() => deliveryStates(page.request, id)).toEqual(["SUCCEEDED", "SUCCEEDED"])
    await page.goto(pathOf(id))
    const event = eventPage(page)
    await event.replay.click()
    await expect(event.connection(second.name)).toBeChecked()

    // Somebody disables a connection while the question is open.
    await send(page.request, "PATCH", `/api/connections/${connections[1]?.id}`, {
      enabled: false,
    })
    await event.confirm.click()

    await expect(event.refused).toContainText("names a connection that is disabled")
    await expect(event.dialog).toBeVisible()
    await expect(event.toast).toHaveCount(0)
    await expect(event.confirm).toBeEnabled()

    // A new question has the connections as they are now, and not the old answer.
    await event.cancel.click()
    await event.replay.click()

    await expect(event.connection(new RegExp(second.name))).toBeDisabled()
    await expect(event.refused).toHaveCount(0)

    // Nothing was sent.
    await event.cancel.click()
    await expect(event.all).toHaveCount(2)
  })

  test("keeps its button off while the answer is on its way", async ({ page }) => {
    const { id } = await eventThrough(page.request, hook, ["/ok"])
    const letGo = await holdBack(page, `**/api/events/${id}/replay`)
    const sent = requestsTo(page, `/api/events/${id}/replay`)
    await page.goto(pathOf(id))
    const event = eventPage(page)
    await event.replay.click()

    await event.confirm.click()

    await expect(event.confirm).toBeDisabled()
    await expect(event.dialog).toBeVisible()

    letGo()

    await expect(event.dialog).toHaveCount(0)
    expect(sent).toHaveLength(1)
  })

  test("is asked for and called off with the keyboard", async ({ page }) => {
    await page.goto(pathOf(stage.order))
    const event = eventPage(page)
    await event.replay.focus()

    await page.keyboard.press("Enter")

    await expect(event.dialog).toBeVisible()

    await page.keyboard.press("Escape")

    await expect(event.dialog).toHaveCount(0)
    await expect(event.replay).toBeFocused()
    await expect(event.all).toHaveCount(6)
  })
})

test.describe("a retry", () => {
  test.beforeEach(async ({ page }) => {
    await signIn(page)
  })

  test("is offered for a delivery that failed, and for no other", async ({ page }) => {
    await page.goto(pathOf(stage.order))
    const event = eventPage(page)
    await expect(event.all).toHaveCount(6)

    for (const destination of [stage.failing, stage.slow]) {
      await expect(event.retry(await numberOf(page, destination))).toBeVisible()
    }
    await expect(event.deliveries.getByRole("button", { name: /^Retry/ })).toHaveCount(2)
  })

  test("sends a failed delivery again, as a delivery of its own", async ({ page }) => {
    const { id } = await eventThrough(page.request, hook, ["/fail"])
    await expect.poll(() => deliveryStates(page.request, id)).toEqual(["FAILED"])
    const before = hook.asked("/fail")
    await page.goto(pathOf(id))
    const event = eventPage(page)

    await event.retry(1).click()

    await expect(event.toast).toHaveText("Delivery #1 is on the way again.")
    await expect(event.all).toHaveCount(2)
    await expect(event.delivery(2)).toContainText("Retry of #1")
    // The one that failed stays as it is, and is not to retry a second time.
    await expect(event.state(1)).toHaveText("Failed")
    await expect(event.attempts(1)).toHaveCount(1)
    await expect(event.retry(1)).toHaveCount(0)
    const again = event.delivery(1).getByRole("link", { name: "Sent again as #2" })
    await expect(again).toHaveAttribute("href", "#delivery-2")
    await expect(page.locator("#delivery-2")).toHaveAttribute("aria-label", "Delivery 2")

    // The retry fails too, and is then the one to retry.
    await expect(event.retry(2)).toBeVisible({ timeout: 20_000 })
    await expect(event.state(2)).toHaveText("Failed")
    expect(hook.asked("/fail")).toBe(before + 1)
  })

  test("shows what the API says about a delivery that was sent again elsewhere", async ({
    page,
  }) => {
    const { id } = await eventThrough(page.request, hook, ["/fail"])
    await expect.poll(() => deliveryStates(page.request, id)).toEqual(["FAILED"])
    await page.goto(pathOf(id))
    const event = eventPage(page)
    await expect(event.retry(1)).toBeVisible()

    const { deliveries } = await (await page.request.get(`/api/events/${id}`)).json()
    await send(page.request, "POST", `/api/deliveries/${deliveries[0].id}/retry`)
    await event.retry(1).click()

    await expect(event.toast).toContainText("This delivery was sent again already.")
    // And the page shows what there is now.
    await expect(event.all).toHaveCount(2)
    await expect(event.retry(1)).toHaveCount(0)
    await expect(event.delivery(1)).toContainText("Sent again as #2")
  })

  test("keeps its button off while the answer is on its way, and after it", async ({ page }) => {
    const { id } = await eventThrough(page.request, hook, ["/fail"])
    await expect.poll(() => deliveryStates(page.request, id)).toEqual(["FAILED"])
    const letGo = await holdBack(page, "**/api/deliveries/*/retry")
    const sent: string[] = []
    page.on("request", (request) => {
      if (request.url().endsWith("/retry")) {
        sent.push(request.method())
      }
    })
    await page.goto(pathOf(id))
    const event = eventPage(page)
    await expect(event.retry(1)).toBeEnabled()
    const letLook = await holdBack(page, `**/api/events/${id}`)

    await event.retry(1).click()

    await expect(event.retry(1)).toBeDisabled()

    letGo()

    // The answer is there, and the page does not have the new delivery yet.
    await expect(event.toast).toHaveText("Delivery #1 is on the way again.")
    await expect(event.retry(1)).toBeDisabled()

    letLook()

    await expect(event.retry(1)).toHaveCount(0)
    await expect(event.all).toHaveCount(2)
    expect(sent).toHaveLength(1)
  })

  test("takes the delivery off the number of failed deliveries in the sidebar at once", async ({
    page,
  }) => {
    const request = page.request
    const { id, destinations } = await eventThrough(request, hook, ["/fail"])
    await expect.poll(() => deliveryStates(request, id)).toEqual(["FAILED"])
    // The retry is under way for some seconds: long enough to look, and at an end before
    // the next test counts.
    await send(request, "PATCH", `/api/destinations/${destinations[0]?.id}`, {
      url: hook.url("/hold"),
      timeoutMs: 5_000,
    })
    const failed = async () => (await (await request.get("/api/stats")).json()).failed.total
    const before = await failed()
    await page.goto(pathOf(id))
    const event = eventPage(page)
    const count = shell(page).failedCount.locator('[aria-hidden="true"]')
    await expect(count).toHaveText(String(before))
    // The sidebar has just asked, so it does not ask by itself for the next 5 seconds.
    const asked = page.waitForResponse((response) => response.url().endsWith("/api/stats"))
    await comeBack(page)
    await (await asked).finished()

    await event.retry(1).click()

    await expect(count).toHaveText(String(before - 1), { timeout: 2_000 })

    await expect
      .poll(() => deliveryStates(request, id), { timeout: 20_000 })
      .toEqual(["FAILED", "FAILED"])
  })
})

test.describe("a visitor who is sent to the sign-in page from an event", () => {
  test("is back at the event after the sign-in", async ({ page }) => {
    await page.goto(pathOf(stage.order))
    await expect(page).toHaveURL(/\/login\?next=/)
    expect(new URL(page.url()).searchParams.get("next")).toBe(pathOf(stage.order))

    const form = authPage(page)
    await form.email.fill(ADMIN.email)
    await form.password.fill(ADMIN.password)
    await form.login.click()

    await expect(page).toHaveURL(pathOf(stage.order))
    await expect(eventPage(page).id).toHaveText(stage.order)
  })
})
