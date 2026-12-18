import { randomUUID } from "node:crypto"

import { expect, type Page, test } from "@playwright/test"

import { ADMIN, send, signIn } from "./support/admin"
import { authPage, bodiesTo, holdBack, refusalOf, refuse, requestsTo } from "./support/auth"
import { comeBack, inMemory, scrollsSideways } from "./support/browser"
import {
  createConnection,
  createDestination,
  createSource,
  FAIL_ANSWER,
  OK_ANSWER,
  startDestination,
  unique,
} from "./support/data"
import {
  allDestinations,
  destinationOf,
  destinationPages,
  expectSignedWith,
  TEST_BODY,
} from "./support/destinations"
import { contrastOf } from "./support/events"
import { shell } from "./support/shell"

const API_KEY = "e2e-api-key-of-billing-Hx4p"
const TEAM = "e2e-team-of-billing-Wq7d"
const SIGNING_SECRET = "e2e-signing-secret-Jm2v"
const UNREACHABLE = "Postfly could not be reached."
/** Where nothing answers: a destination that the tests do not send to. */
const NOWHERE = "http://127.0.0.1:9"

interface Destination {
  id: string
  name: string
}

/** What the tests of this file look at and leave as it is. It is made once, through the API. */
interface Stage {
  /** A destination with what Postfly gives it by itself. */
  plain: Destination
  /** A destination with every setting, two headers and a signing secret. */
  full: Destination
  paused: Destination
}

let stage: Stage

test.beforeAll(async ({ playwright, baseURL }) => {
  const request = await playwright.request.newContext({ baseURL })
  await send(request, "POST", "/api/auth/login", ADMIN)
  stage = {
    plain: await createDestination(request, `${NOWHERE}/plain`),
    full: await createDestination(request, `${NOWHERE}/full`, {
      headers: { "X-Api-Key": API_KEY, "X-Team": TEAM },
      signingSecret: SIGNING_SECRET,
      timeoutMs: 2500,
      maxConcurrency: 2,
    }),
    paused: await createDestination(request, `${NOWHERE}/paused`, { paused: true }),
  }
  await request.dispose()
})

const pathOf = (id: string) => `/destinations/view?id=${id}`

/** An id as the breadcrumbs write it until they know the name of its thing. */
const shortId = (id: string) => `${id.slice(0, 8)}…${id.slice(-4)}`

/** The id of the destination that the address of the page names. */
const idInAddress = (page: Page) => new URL(page.url()).searchParams.get("id") ?? ""

/** What the form says about a name that it gives two headers. */
const twice = (name: string) =>
  `Two of the headers are named ${name}. Give each header a name of its own.`

/** Holds back the requests of a kind to a URL until the test lets them go. */
async function holdBackOf(page: Page, url: string, method: string) {
  let letGo = () => {}
  const held = new Promise<void>((resolve) => (letGo = resolve))
  await page.route(url, async (route) => {
    if (route.request().method() === method) {
      await held
    }
    await route.continue()
  })
  return letGo
}

test.describe("the list of destinations", () => {
  test.beforeEach(async ({ page }) => {
    await signIn(page)
  })

  test("has every destination of the API, in its order", async ({ page }) => {
    await page.goto("/destinations")
    const list = destinationPages(page)

    await expect(list.table.getByRole("columnheader")).toHaveText(["Name", "URL", "Status"])
    const names = (await allDestinations(page.request)).map((destination) => destination.name)
    await expect(list.names).toHaveText(names)
    await expect(shell(page).heading).toHaveText("Destinations")
    await expect(page).toHaveTitle("Destinations · Postfly")
    await expect(shell(page).current).toHaveText("Destinations")
  })

  test("says of a destination where it is and whether it gets its deliveries", async ({ page }) => {
    await page.goto("/destinations")
    const { cell } = destinationPages(page)

    await expect(cell(stage.plain.name, 1)).toHaveText(`${NOWHERE}/plain`)
    await expect(cell(stage.plain.name, 2)).toHaveText("Active")
    await expect(cell(stage.paused.name, 2)).toHaveText("Paused")
  })

  test("leads to the page of a destination by its name", async ({ page }) => {
    await page.goto("/destinations")
    const list = destinationPages(page)

    await list.row(stage.full.name).getByRole("link", { name: stage.full.name }).click()

    await expect(page).toHaveURL(pathOf(stage.full.id))
    await expect(shell(page).heading).toHaveText(stage.full.name)
  })

  test("leads to the form of a new destination", async ({ page }) => {
    await page.goto("/destinations")

    await destinationPages(page).newDestination.click()

    await expect(page).toHaveURL(/\/destinations\/new$/)
    await expect(shell(page).heading).toHaveText("New destination")
  })

  test("says that there are no destinations yet, with the way to the first one", async ({
    page,
  }) => {
    await page.route("**/api/destinations", (route) => route.fulfill({ json: { items: [] } }))
    await page.goto("/destinations")
    const list = destinationPages(page)

    await expect(list.nothing).toContainText("No destinations yet")
    await expect(list.table).toHaveCount(0)

    await list.nothing.getByRole("link", { name: "New destination" }).click()

    await expect(page).toHaveURL(/\/destinations\/new$/)
  })

  test("has gray bars until the destinations are there", async ({ page }) => {
    const letGo = await holdBack(page, "**/api/destinations")
    await page.goto("/destinations")
    const list = destinationPages(page)

    await expect(list.loadingList).toBeVisible()
    await expect(list.table).toHaveCount(0)
    await expect(list.nothing).toHaveCount(0)
    // The way to a new destination needs no list.
    await expect(list.newDestination).toBeVisible()

    letGo()

    await expect(list.row(stage.plain.name)).toBeVisible()
    await expect(list.loadingList).toHaveCount(0)
  })

  test("says when the destinations could not be loaded, and tries again", async ({ page }) => {
    await page.route("**/api/destinations", (route) => route.abort())
    await page.goto("/destinations")
    const list = destinationPages(page)

    await expect(list.problem).toContainText(UNREACHABLE, { timeout: 15_000 })
    await expect(list.table).toHaveCount(0)

    await page.unroute("**/api/destinations")
    await list.problem.getByRole("button", { name: "Try again" }).click()

    await expect(list.row(stage.plain.name)).toBeVisible()
    await expect(list.problem).toHaveCount(0)
  })

  test("fits a phone, with a URL that is long", async ({ page }) => {
    const long = await createDestination(page.request, `${NOWHERE}/${"long-path/".repeat(30)}`)
    await page.setViewportSize({ width: 390, height: 844 })
    await page.goto("/destinations")
    const list = destinationPages(page)

    await expect(list.row(long.name)).toBeVisible()
    expect(await scrollsSideways(page)).toBe(false)
    await expect(list.newDestination).toBeVisible()
  })
})

test.describe("the form of a new destination", () => {
  test.beforeEach(async ({ page }) => {
    await signIn(page)
  })

  test("starts empty, and says what Postfly gives a destination by itself", async ({ page }) => {
    await page.goto("/destinations/new")
    const form = destinationPages(page)

    await expect(form.name).toHaveValue("")
    await expect(form.url).toHaveValue("")
    await expect(form.headerList).toHaveCount(0)
    await expect(form.secret).toHaveValue("")
    await expect(form.stopSigning).toHaveCount(0)
    await expect(form.timeout).toHaveValue("")
    await expect(form.timeout).toHaveAttribute("placeholder", "10000")
    await expect(form.field("Timeout in milliseconds")).toContainText("10000 if this is empty.")
    await expect(form.concurrency).toHaveValue("")
    await expect(form.concurrency).toHaveAttribute("placeholder", "5")
    await expect(form.field("Deliveries at once")).toContainText("5 if this is empty.")
    await expect(form.startPaused).not.toBeChecked()
    // Nothing has been sent there yet.
    await expect(form.field("URL")).not.toContainText("from now on")
    await expect(shell(page).breadcrumbs.getByRole("listitem")).toHaveText([
      "Destinations",
      "New destination",
    ])
    await expect(page).toHaveTitle("New destination · Postfly")
    await expect(shell(page).current).toHaveText("Destinations")
  })

  test("creates a destination from a name and a URL, and shows its page", async ({ page }) => {
    const name = unique("Billing")
    const url = `${NOWHERE}/${randomUUID()}`
    await page.goto("/destinations/new")
    const form = destinationPages(page)
    const sent = bodiesTo(page, "/api/destinations", "POST")

    await form.name.fill(name)
    await form.url.fill(url)
    await form.create.click()

    await expect(page).toHaveURL(/\/destinations\/view\?id=/)
    await expect(shell(page).heading).toHaveText(name)
    await expect(form.toast).toContainText(`${name} is created.`)
    expect(sent()).toEqual([{ name, url, paused: false }])
    expect(await destinationOf(page.request, idInAddress(page))).toMatchObject({
      name,
      url,
      headerNames: [],
      signingSecretSet: false,
      timeoutMs: 10_000,
      maxConcurrency: 5,
      paused: false,
    })
    await expect(form.address).toHaveText(url)
    await expect(form.badge).toHaveText("Active")

    await shell(page).breadcrumbs.getByRole("link", { name: "Destinations" }).click()

    await expect(form.row(name)).toBeVisible()
  })

  test("sends what was typed, for a destination with every setting", async ({ page }) => {
    const name = unique("Orders")
    const url = `${NOWHERE}/${randomUUID()}`
    await page.goto("/destinations/new")
    const form = destinationPages(page)
    const sent = bodiesTo(page, "/api/destinations", "POST")

    await form.name.fill(name)
    await form.url.fill(url)
    await form.addHeader.click()
    await form.addedName(1).fill("X-Api-Key")
    await form.addedValue(1).fill(API_KEY)
    await form.addHeader.click()
    await form.addedName(2).fill("X-Team")
    await form.addedValue(2).fill(TEAM)
    await form.secret.fill(SIGNING_SECRET)
    await form.timeout.fill("2500")
    await form.concurrency.fill("2")
    await form.startPaused.click()
    await form.create.click()

    await expect(shell(page).heading).toHaveText(name)
    expect(sent()).toEqual([
      {
        name,
        url,
        headers: { "X-Api-Key": API_KEY, "X-Team": TEAM },
        signingSecret: SIGNING_SECRET,
        timeoutMs: 2500,
        maxConcurrency: 2,
        paused: true,
      },
    ])
    const made = await destinationOf(page.request, idInAddress(page))
    expect(made).toMatchObject({
      name,
      url,
      signingSecretSet: true,
      signingSecretHint: SIGNING_SECRET.slice(-4),
      timeoutMs: 2500,
      maxConcurrency: 2,
      paused: true,
    })
    expect([...(made.headerNames ?? [])].sort()).toEqual(["X-Api-Key", "X-Team"])
    // The page has the headers by their names, and none of their values.
    await expect(form.known("X-Api-Key")).toBeVisible()
    await expect(form.known("X-Team")).toBeVisible()
    await expect(form.badge).toHaveText("Paused")
    expect(await page.content()).not.toContain(API_KEY)
  })

  test("adds headers row by row, and leaves out a row that is taken away", async ({ page }) => {
    const name = unique("Rows")
    await page.goto("/destinations/new")
    const form = destinationPages(page)
    const sent = bodiesTo(page, "/api/destinations", "POST")
    await form.name.fill(name)
    await form.url.fill(`${NOWHERE}/rows`)

    for (const n of [1, 2, 3]) {
      await form.addHeader.click()
      await form.addedName(n).fill(`X-Row-${n}`)
      await form.addedValue(n).fill(`value ${n}`)
    }
    await form.leaveOut(2).click()

    // The rows are counted again, and each keeps what was typed into it.
    await expect(form.headerList.getByRole("listitem")).toHaveCount(2)
    await expect(form.addedName(1)).toHaveValue("X-Row-1")
    await expect(form.addedName(2)).toHaveValue("X-Row-3")
    await expect(form.addedValue(2)).toHaveValue("value 3")
    await form.create.click()

    await expect(shell(page).heading).toHaveText(name)
    expect(sent()[0]?.headers).toEqual({ "X-Row-1": "value 1", "X-Row-3": "value 3" })
  })

  test("sends no header for a row with nothing in it", async ({ page }) => {
    const name = unique("Empty row")
    await page.goto("/destinations/new")
    const form = destinationPages(page)
    const sent = bodiesTo(page, "/api/destinations", "POST")
    await form.name.fill(name)
    await form.url.fill(`${NOWHERE}/empty-row`)

    await form.addHeader.click()
    await form.create.click()

    await expect(shell(page).heading).toHaveText(name)
    expect(sent()).toEqual([{ name, url: `${NOWHERE}/empty-row`, paused: false }])
  })

  test("says when two headers have one name, and sends nothing until they have not", async ({
    page,
  }) => {
    const name = unique("Twice")
    await page.goto("/destinations/new")
    const form = destinationPages(page)
    const sent = bodiesTo(page, "/api/destinations", "POST")
    // What the API said about the request before is not what holds back this one.
    await refusalOf(page, "POST", () => form.create.click())
    await expect(form.field("Name").getByRole("alert")).toBeVisible()
    await form.name.fill(name)
    await form.url.fill(`${NOWHERE}/twice`)
    await form.addHeader.click()
    await form.addedName(1).fill("X-Same")
    await form.addedValue(1).fill("one")
    await form.addHeader.click()
    await form.addedName(2).fill("X-Same")
    await form.addedValue(2).fill("two")

    await form.create.click()

    await expect(form.headers.getByRole("alert")).toHaveText(twice("X-Same"))
    await expect(form.refusals).toHaveCount(1)
    await expect(form.name).not.toHaveAttribute("aria-invalid")
    expect(sent()).toHaveLength(1)

    await form.addedName(2).fill("X-Other")
    await form.create.click()

    await expect(shell(page).heading).toHaveText(name)
    expect(sent()[1]?.headers).toEqual({ "X-Same": "one", "X-Other": "two" })
  })

  test("says when two headers have no name", async ({ page }) => {
    await page.goto("/destinations/new")
    const form = destinationPages(page)
    const sent = bodiesTo(page, "/api/destinations", "POST")
    await form.name.fill(unique("Nameless"))
    await form.url.fill(`${NOWHERE}/nameless`)
    await form.addHeader.click()
    await form.addedValue(1).fill("one")
    await form.addHeader.click()
    await form.addedValue(2).fill("two")

    await form.create.click()

    await expect(form.headers.getByRole("alert")).toHaveText(
      "Two of the headers have no name. Give each header a name of its own."
    )
    expect(sent()).toEqual([])
  })

  test("shows what the API says about the headers, at the headers", async ({ page }) => {
    await page.goto("/destinations/new")
    const form = destinationPages(page)
    await form.name.fill(unique("Headers"))
    await form.url.fill(`${NOWHERE}/headers`)
    await form.addHeader.click()

    await form.addedName(1).fill("No Header")
    await form.addedValue(1).fill("value")
    const badName = await refusalOf(page, "POST", () => form.create.click())

    expect(badName.details.field).toBe("headers")
    await expect(form.headers.getByRole("alert")).toHaveText(badName.message)
    await expect(form.refusals).toHaveCount(1)

    await form.addedName(1).fill("X-Without-Value")
    await form.addedValue(1).fill("")
    const noValue = await refusalOf(page, "POST", () => form.create.click())

    expect(noValue.message).toContain("X-Without-Value has no value")
    await expect(form.headers.getByRole("alert")).toHaveText(noValue.message)

    // The same name in another case: the API sees that, and the form leaves it to the API.
    await form.addedName(1).fill("X-Case")
    await form.addedValue(1).fill("one")
    await form.addHeader.click()
    await form.addedName(2).fill("x-case")
    await form.addedValue(2).fill("two")
    const inAnotherCase = await refusalOf(page, "POST", () => form.create.click())

    expect(inAnotherCase.details.field).toBe("headers")
    await expect(form.headers.getByRole("alert")).toHaveText(inAnotherCase.message)
    await expect(page).toHaveURL(/\/destinations\/new$/)
  })

  test("shows what the API says about a name and a URL, at the field", async ({ page }) => {
    await page.goto("/destinations/new")
    const form = destinationPages(page)

    const noName = await refusalOf(page, "POST", () => form.create.click())

    expect(noName.details.field).toBe("name")
    await expect(form.field("Name").getByRole("alert")).toHaveText(noName.message)
    await expect(form.name).toHaveAttribute("aria-invalid", "true")
    await expect(form.url).not.toHaveAttribute("aria-invalid")
    await expect(form.refusals).toHaveCount(1)

    await form.name.fill(unique("Nowhere"))
    const noUrl = await refusalOf(page, "POST", () => form.create.click())

    expect(noUrl.details.field).toBe("url")
    await expect(form.field("URL").getByRole("alert")).toHaveText(noUrl.message)
    await expect(form.url).toHaveAttribute("aria-invalid", "true")
    await expect(form.name).not.toHaveAttribute("aria-invalid")

    await form.url.fill("ftp://files.test/in")
    const wrongUrl = await refusalOf(page, "POST", () => form.create.click())

    expect(wrongUrl.details.field).toBe("url")
    expect(wrongUrl.message).not.toBe(noUrl.message)
    await expect(form.field("URL").getByRole("alert")).toHaveText(wrongUrl.message)
    await expect(form.url).toHaveValue("ftp://files.test/in")
    // The button is there for the next try.
    await expect(form.create).toBeEnabled()
  })

  test("sends numbers as they were typed, and shows what the API says about them", async ({
    page,
  }) => {
    await page.goto("/destinations/new")
    const form = destinationPages(page)
    const sent = bodiesTo(page, "/api/destinations", "POST")
    await form.name.fill(unique("Numbers"))
    await form.url.fill(`${NOWHERE}/numbers`)

    await form.timeout.fill("soon")
    const notANumber = await refusalOf(page, "POST", () => form.create.click())

    // What is no number goes as it was typed, and the API says what is wrong with it.
    expect(sent()[0]?.timeoutMs).toBe("soon")
    expect(notANumber.details.field).toBe("timeoutMs")
    await expect(form.field("Timeout in milliseconds").getByRole("alert")).toHaveText(
      notANumber.message
    )
    await expect(form.timeout).toHaveAttribute("aria-invalid", "true")

    await form.timeout.fill("50")
    const tooShort = await refusalOf(page, "POST", () => form.create.click())

    expect(sent()[1]?.timeoutMs).toBe(50)
    expect(tooShort.details.field).toBe("timeoutMs")
    await expect(form.field("Timeout in milliseconds").getByRole("alert")).toHaveText(
      tooShort.message
    )

    await form.timeout.fill("")
    await form.concurrency.fill("0")
    const none = await refusalOf(page, "POST", () => form.create.click())

    expect(sent()[2]).not.toHaveProperty("timeoutMs")
    expect(sent()[2]?.maxConcurrency).toBe(0)
    expect(none.details.field).toBe("maxConcurrency")
    await expect(form.field("Deliveries at once").getByRole("alert")).toHaveText(none.message)
    await expect(form.refusals).toHaveCount(1)
  })

  test("shows below the fields what the API says about no field of the screen", async ({
    page,
  }) => {
    const words = "The destination cannot be created today."
    await page.goto("/destinations/new")
    const form = destinationPages(page)
    const atAField = page.getByRole("main").locator('[data-slot="field"]').getByRole("alert")
    await form.name.fill(unique("Refused"))

    await refuse(page, "**/api/destinations", "POST", words)
    await form.create.click()

    await expect(form.refusals).toHaveText([words])
    await expect(atAField).toHaveCount(0)
    await expect(form.headers.getByRole("alert")).toHaveCount(0)

    // About the pause, which the form of a new destination has.
    await page.unroute("**/api/destinations")
    await refuse(page, "**/api/destinations", "POST", "It cannot start paused.", "paused")
    await form.create.click()

    await expect(form.field("Start paused").getByRole("alert")).toHaveText(
      "It cannot start paused."
    )
    await expect(form.refusals).toHaveCount(1)
  })

  test("says when Postfly could not be reached, and creates it at the next try", async ({
    page,
  }) => {
    const name = unique("Late")
    await page.goto("/destinations/new")
    const form = destinationPages(page)
    await form.name.fill(name)
    await form.url.fill(`${NOWHERE}/late`)

    await page.route("**/api/destinations", (route) => route.abort())
    await form.create.click()

    await expect(form.refusals).toContainText(UNREACHABLE)
    await expect(form.name).toHaveValue(name)

    await page.unroute("**/api/destinations")
    await form.create.click()

    await expect(shell(page).heading).toHaveText(name)
    await expect(form.refusals).toHaveCount(0)
  })

  test("keeps its button off while the answer is on its way", async ({ page }) => {
    const name = unique("Slow")
    const letGo = await holdBack(page, "**/api/destinations")
    await page.goto("/destinations/new")
    const form = destinationPages(page)
    const sent = bodiesTo(page, "/api/destinations", "POST")
    await form.name.fill(name)
    await form.url.fill(`${NOWHERE}/slow`)

    await form.create.click()

    await expect(form.create).toBeDisabled()
    // The key that sends a form sends nothing either.
    await form.name.press("Enter")
    expect(sent()).toHaveLength(1)

    letGo()

    await expect(shell(page).heading).toHaveText(name)
    expect(sent()).toHaveLength(1)
  })

  test("is sent with the key that sends a form", async ({ page }) => {
    const name = unique("Typed")
    await page.goto("/destinations/new")
    const form = destinationPages(page)

    await form.name.fill(name)
    await form.url.fill(`${NOWHERE}/typed`)
    await form.url.press("Enter")

    await expect(shell(page).heading).toHaveText(name)
  })

  test("is left with Cancel, and creates nothing", async ({ page }) => {
    const before = (await allDestinations(page.request)).length
    await page.goto("/destinations/new")
    const form = destinationPages(page)
    await form.name.fill(unique("Never"))

    await form.cancel.click()

    await expect(page).toHaveURL(/\/destinations$/)
    await expect(form.row(stage.plain.name)).toBeVisible()
    expect(await allDestinations(page.request)).toHaveLength(before)
  })

  test("types secrets as passwords, and lets nothing fill a field in", async ({ page }) => {
    await page.goto("/destinations/new")
    const form = destinationPages(page)
    await form.addHeader.click()

    await expect(form.secret).toHaveAttribute("type", "password")
    await expect(form.addedValue(1)).toHaveAttribute("type", "password")
    await expect(form.addedName(1)).not.toHaveAttribute("type", "password")
    for (const field of [form.name, form.url, form.secret, form.addedName(1), form.addedValue(1)]) {
      await expect(field).toHaveAttribute("autocomplete", "off")
    }
  })

  test("keeps nothing of the secrets that were typed, once the destination is made", async ({
    page,
  }) => {
    const name = unique("Secret")
    const value = "typed-header-value-Bv62n"
    const secret = "typed-signing-secret-Pk38c"
    await page.goto("/destinations/new")
    const form = destinationPages(page)
    await form.name.fill(name)
    await form.url.fill(`${NOWHERE}/secret`)
    await form.addHeader.click()
    await form.addedName(1).fill("X-Token")

    await form.addedValue(1).fill(value)
    await form.secret.fill(secret)
    // The check finds a text that is there.
    expect(await inMemory(page, value)).toBe(true)
    expect(await inMemory(page, secret)).toBe(true)
    await form.create.click()

    await expect(shell(page).heading).toHaveText(name)
    await expect.poll(() => inMemory(page, value)).toBe(false)
    await expect.poll(() => inMemory(page, secret)).toBe(false)
    expect((await destinationOf(page.request, idInAddress(page))).signingSecretHint).toBe(
      secret.slice(-4)
    )
  })

  test("says where to read about the headers and the signature", async ({ page }) => {
    await page.goto("/destinations/new")
    const form = destinationPages(page)
    const headers = form.headers.getByRole("link", { name: "which headers a destination can have" })
    const signing = form.field("Signing secret").getByRole("link")

    await expect(headers).toHaveAttribute(
      "href",
      /\/docs\/deliveries\.md#2-the-headers-of-the-destination$/
    )
    await expect(signing).toHaveText("how to check a signature")
    await expect(signing).toHaveAttribute(
      "href",
      /\/docs\/deliveries\.md#checking-that-a-request-comes-from-postfly$/
    )
    for (const link of [headers, signing]) {
      await expect(link).toHaveAttribute("target", "_blank")
      await expect(link).toHaveAttribute("rel", "noreferrer")
    }
  })

  test("fits a phone, with headers", async ({ page }) => {
    await page.setViewportSize({ width: 390, height: 844 })
    await page.goto("/destinations/new")
    const form = destinationPages(page)

    await form.addHeader.click()
    await form.addHeader.click()

    await expect(form.create).toBeVisible()
    expect(await scrollsSideways(page)).toBe(false)
  })
})

test.describe("the page of a destination", () => {
  test.beforeEach(async ({ page }) => {
    await signIn(page)
  })

  test("says what the destination is, and where it is", async ({ page }) => {
    await page.goto(pathOf(stage.plain.id))
    const destination = destinationPages(page)

    await expect(shell(page).heading).toHaveText(stage.plain.name)
    await expect(destination.badge).toHaveText("Active")
    await expect(destination.address).toHaveText(`${NOWHERE}/plain`)
    await expect(shell(page).breadcrumbs.getByRole("listitem")).toHaveText([
      "Destinations",
      stage.plain.name,
    ])
    await expect(page).toHaveTitle("Destination · Postfly")
    await expect(shell(page).current).toHaveText("Destinations")
    await expect(destination.pause).toBeVisible()
    await expect(destination.warning).toHaveCount(0)
  })

  test("says that a paused destination gets nothing until it is resumed", async ({ page }) => {
    await page.goto(pathOf(stage.paused.id))
    const destination = destinationPages(page)

    await expect(destination.badge).toHaveText("Paused")
    await expect(destination.warning).toHaveText(
      "The destination is paused: nothing is sent to it, and its deliveries wait. They are sent" +
        " when it is resumed."
    )
    await expect(destination.resume).toBeVisible()
    await expect(destination.pause).toHaveCount(0)
    // Its settings have no pause: the buttons are for that.
    await expect(destination.startPaused).toHaveCount(0)
  })

  test("says what it is in words that can be read", async ({ page }) => {
    const { badge, warning } = destinationPages(page)

    await page.goto(pathOf(stage.plain.id))
    expect(await contrastOf(badge)).toBeGreaterThanOrEqual(4.5)

    await page.goto(pathOf(stage.paused.id))
    expect(await contrastOf(badge)).toBeGreaterThanOrEqual(4.5)
    expect(await contrastOf(warning)).toBeGreaterThanOrEqual(4.5)
  })

  test("asks for its destination once, for the page and for the breadcrumbs", async ({ page }) => {
    const asked = requestsTo(page, `/api/destinations/${stage.plain.id}`)
    await page.goto(pathOf(stage.plain.id))

    await expect(shell(page).breadcrumbs.getByRole("listitem")).toHaveText([
      "Destinations",
      stage.plain.name,
    ])
    await expect(shell(page).heading).toHaveText(stage.plain.name)
    expect(asked).toHaveLength(1)
  })

  test("says where to read about a test request", async ({ page }) => {
    await page.goto(pathOf(stage.plain.id))
    const link = destinationPages(page).testing.getByRole("link", {
      name: "what a test request is",
    })

    await expect(link).toHaveAttribute("href", /\/docs\/deliveries\.md#a-test-request$/)
    await expect(link).toHaveAttribute("target", "_blank")
    await expect(link).toHaveAttribute("rel", "noreferrer")
  })

  test("has gray bars until the destination is there", async ({ page }) => {
    const letGo = await holdBack(page, `**/api/destinations/${stage.plain.id}`)
    await page.goto(pathOf(stage.plain.id))
    const destination = destinationPages(page)

    await expect(destination.loading).toBeVisible()
    await expect(destination.save).toHaveCount(0)
    await expect(destination.sendTest).toHaveCount(0)
    // The breadcrumbs have the id of the address until the name is known.
    await expect(shell(page).breadcrumbs.getByRole("listitem")).toHaveText([
      "Destinations",
      shortId(stage.plain.id),
    ])

    letGo()

    await expect(shell(page).heading).toHaveText(stage.plain.name)
    await expect(destination.loading).toHaveCount(0)
  })

  test("says when the destination could not be loaded, and tries again", async ({ page }) => {
    await page.route(`**/api/destinations/${stage.plain.id}`, (route) => route.abort())
    await page.goto(pathOf(stage.plain.id))
    const destination = destinationPages(page)

    await expect(destination.problem).toContainText(UNREACHABLE, { timeout: 15_000 })
    await expect(
      destination.problem.getByRole("link", { name: "Back to the destinations" })
    ).toBeVisible()

    await page.unroute(`**/api/destinations/${stage.plain.id}`)
    await destination.problem.getByRole("button", { name: "Try again" }).click()

    await expect(shell(page).heading).toHaveText(stage.plain.name)
    await expect(destination.problem).toHaveCount(0)
  })

  test("says that there is no such destination, in the words of the API, and asks once", async ({
    page,
  }) => {
    await page.clock.install()
    const nobody = randomUUID()
    const asked = requestsTo(page, `/api/destinations/${nobody}`)
    await page.goto(pathOf(nobody))
    const destination = destinationPages(page)

    await expect(destination.problem).toContainText("There is no destination with this id.")
    await expect(destination.problem.getByRole("button", { name: "Try again" })).toHaveCount(0)
    await expect(destination.save).toHaveCount(0)
    await page.clock.fastForward(30_000)
    await comeBack(page)
    await page.clock.fastForward(30_000)
    expect(asked).toHaveLength(1)

    await destination.problem.getByRole("link", { name: "Back to the destinations" }).click()

    await expect(page).toHaveURL(/\/destinations$/)
  })

  test("shows what the API says about an id that is none", async ({ page }) => {
    const answer = await page.request.get("/api/destinations/not-an-id")
    const { error } = (await answer.json()) as { error: { message: string } }
    await page.goto("/destinations/view?id=not-an-id")
    const destination = destinationPages(page)

    await expect(destination.problem).toContainText(error.message)
    await expect(destination.problem.getByRole("button", { name: "Try again" })).toHaveCount(0)
    await expect(shell(page).breadcrumbs.getByRole("listitem")).toHaveText([
      "Destinations",
      "not-an-id",
    ])
  })

  test("says that an address without an id names no destination, and asks nothing", async ({
    page,
  }) => {
    const asked: string[] = []
    page.on("request", (request) => {
      if (new URL(request.url()).pathname.startsWith("/api/destinations")) {
        asked.push(request.url())
      }
    })
    await page.goto("/destinations/view")
    const destination = destinationPages(page)

    await expect(destination.problem).toContainText("This address names no destination.")
    await expect(shell(page).breadcrumbs.getByRole("listitem")).toHaveText([
      "Destinations",
      "Destination",
    ])
    expect(asked).toEqual([])

    // An id with nothing in it is none either.
    await page.goto("/destinations/view?id=")

    await expect(destination.problem).toContainText("This address names no destination.")
    expect(asked).toEqual([])

    await destination.problem.getByRole("link", { name: "Back to the destinations" }).click()

    await expect(page).toHaveURL(/\/destinations$/)
  })

  test("says that its destination is gone when somebody else deleted it", async ({ page }) => {
    const gone = await createDestination(page.request, `${NOWHERE}/gone`)
    await page.goto(pathOf(gone.id))
    const destination = destinationPages(page)
    await expect(shell(page).heading).toHaveText(gone.name)

    await send(page.request, "DELETE", `/api/destinations/${gone.id}`)
    await comeBack(page)

    // Not the destination of the last answer, with settings to save for nothing.
    await expect(destination.problem).toContainText("There is no destination with this id.")
    await expect(destination.save).toHaveCount(0)
    await expect(destination.remove).toHaveCount(0)
    await expect(destination.sendTest).toHaveCount(0)
    await expect(shell(page).breadcrumbs.getByRole("listitem")).toHaveText([
      "Destinations",
      shortId(gone.id),
    ])
  })

  test("fits a phone, with a URL that is long and headers", async ({ page }) => {
    const long = await createDestination(page.request, `${NOWHERE}/${"long-path/".repeat(30)}`, {
      headers: { "X-A-Header-With-A-Name-That-Is-Long-Enough-To-Wrap": "value" },
    })
    await page.setViewportSize({ width: 390, height: 844 })
    await page.goto(pathOf(long.id))
    const destination = destinationPages(page)

    await expect(destination.remove).toBeVisible()
    await destination.addHeader.click()
    expect(await scrollsSideways(page)).toBe(false)
  })
})

test.describe("a test request", () => {
  let hook: Awaited<ReturnType<typeof startDestination>>

  test.beforeEach(async ({ page }) => {
    hook = await startDestination()
    await signIn(page)
  })

  test.afterEach(async () => {
    await hook.close()
  })

  test("is sent as a delivery is, with the headers and the signature of the destination", async ({
    page,
  }) => {
    const destination = await createDestination(page.request, hook.url("/ok"), {
      headers: { "X-Api-Key": API_KEY },
      signingSecret: SIGNING_SECRET,
    })
    await page.goto(pathOf(destination.id))
    const tester = destinationPages(page)
    await expect(tester.outcome).toHaveCount(0)

    await tester.sendTest.click()

    await expect(tester.outcome.locator('[data-slot="badge"]')).toHaveText("Succeeded")
    await expect(tester.outcome).toContainText("Status 200")
    await expect(tester.outcome).toContainText(/\d+ ms/)
    await expect(tester.answer).toHaveText(OK_ANSWER)
    const [request] = hook.received("/ok")
    expect(hook.received("/ok")).toHaveLength(1)
    expect(JSON.parse(request?.body ?? "")).toEqual(TEST_BODY)
    expect(request?.headers["postfly-test"]).toBe("true")
    expect(request?.headers["x-api-key"]).toBe(API_KEY)
    expectSignedWith(request ?? { headers: {}, body: "" }, SIGNING_SECRET)
  })

  test("is not signed for a destination without a signing secret", async ({ page }) => {
    const destination = await createDestination(page.request, hook.url("/ok"))
    await page.goto(pathOf(destination.id))
    const tester = destinationPages(page)

    await tester.sendTest.click()

    await expect(tester.outcome).toContainText("Status 200")
    expect(hook.received("/ok")[0]?.headers).not.toHaveProperty("postfly-signature")
  })

  test("says when the destination refused it, with the start of its answer", async ({ page }) => {
    const destination = await createDestination(page.request, hook.url("/fail"))
    await page.goto(pathOf(destination.id))
    const tester = destinationPages(page)

    await tester.sendTest.click()

    await expect(tester.outcome.locator('[data-slot="badge"]')).toHaveText("Failed")
    await expect(tester.outcome).toContainText("Status 500")
    await expect(tester.answer).toHaveText(FAIL_ANSWER)
  })

  test("says when the destination did not answer in time", async ({ page }) => {
    const destination = await createDestination(page.request, hook.url("/hold"), {
      timeoutMs: 100,
    })
    await page.goto(pathOf(destination.id))
    const tester = destinationPages(page)

    await tester.sendTest.click()

    await expect(tester.outcome.locator('[data-slot="badge"]')).toHaveText("Failed")
    await expect(tester.outcome).toContainText("No answer")
    await expect(tester.outcome).toContainText("The destination did not answer within 100 ms.")
    await expect(tester.answer).toHaveCount(0)
  })

  test("goes to a paused destination too, which stays paused", async ({ page }) => {
    const destination = await createDestination(page.request, hook.url("/ok"), { paused: true })
    await page.goto(pathOf(destination.id))
    const tester = destinationPages(page)
    await expect(tester.badge).toHaveText("Paused")

    await tester.sendTest.click()

    await expect(tester.outcome).toContainText("Status 200")
    expect(hook.asked("/ok")).toBe(1)
    await expect(tester.badge).toHaveText("Paused")
    expect((await destinationOf(page.request, destination.id)).paused).toBe(true)
  })

  test("goes to the destination as it is saved, and not as it is typed", async ({ page }) => {
    const destination = await createDestination(page.request, hook.url("/ok"))
    await page.goto(pathOf(destination.id))
    const tester = destinationPages(page)

    await tester.url.fill(hook.url("/fail"))
    await tester.sendTest.click()

    await expect(tester.outcome).toContainText("Status 200")
    expect(hook.asked("/fail")).toBe(0)
    // What was typed is still there, to be saved.
    await expect(tester.url).toHaveValue(hook.url("/fail"))
    await expect(tester.save).toBeEnabled()
  })

  test("shows the answer as text, and as nothing else", async ({ page }) => {
    const markup = '<img src="/brand/postfly-mark.svg" alt="from the answer"><b>bold</b>'
    await page.route(`**/api/destinations/${stage.plain.id}/test`, (route) =>
      route.fulfill({
        json: {
          succeeded: true,
          statusCode: 200,
          durationMs: 12,
          responseSnippet: markup,
          error: null,
        },
      })
    )
    await page.goto(pathOf(stage.plain.id))
    const tester = destinationPages(page)

    await tester.sendTest.click()

    await expect(tester.answer).toHaveText(markup)
    await expect(tester.outcome.locator("img, b")).toHaveCount(0)
    await expect(tester.outcome).toContainText("12 ms")
  })

  test("shows only what came of the last one", async ({ page }) => {
    const destination = await createDestination(page.request, hook.url("/ok"))
    await page.goto(pathOf(destination.id))
    const tester = destinationPages(page)
    await tester.sendTest.click()
    await expect(tester.outcome).toContainText("Status 200")

    await page.route(`**/api/destinations/${destination.id}/test`, (route) =>
      route.fulfill({
        json: {
          succeeded: false,
          statusCode: null,
          durationMs: 3,
          responseSnippet: null,
          error: "The connection was refused.",
        },
      })
    )
    await tester.sendTest.click()

    await expect(tester.outcome).toHaveCount(1)
    await expect(tester.outcome.locator('[data-slot="badge"]')).toHaveText("Failed")
    await expect(tester.outcome).toContainText("The connection was refused.")
    await expect(tester.outcome).not.toContainText("Status 200")
  })

  test("shows what the API says when it refuses, and nothing that came before", async ({
    page,
  }) => {
    const destination = await createDestination(page.request, hook.url("/ok"))
    await page.goto(pathOf(destination.id))
    const tester = destinationPages(page)
    await tester.sendTest.click()
    await expect(tester.outcome).toContainText("Status 200")

    await page.route(`**/api/destinations/${destination.id}/test`, (route) => route.abort())
    await tester.sendTest.click()

    await expect(tester.testing.getByRole("alert")).toContainText(UNREACHABLE)
    await expect(tester.outcome).toHaveCount(0)

    await page.unroute(`**/api/destinations/${destination.id}/test`)
    await tester.sendTest.click()

    await expect(tester.outcome).toContainText("Status 200")
    await expect(tester.testing.getByRole("alert")).toHaveCount(0)
  })

  test("keeps its button off while the answer is on its way", async ({ page }) => {
    const destination = await createDestination(page.request, hook.url("/ok"))
    const letGo = await holdBack(page, `**/api/destinations/${destination.id}/test`)
    await page.goto(pathOf(destination.id))
    const tester = destinationPages(page)
    const sent = requestsTo(page, `/api/destinations/${destination.id}/test`)

    await tester.sendTest.click()

    await expect(tester.sendTest).toBeDisabled()
    await expect(tester.sendTest.locator(".animate-spin")).toBeVisible()
    expect(sent).toHaveLength(1)

    letGo()

    await expect(tester.outcome).toContainText("Status 200")
    await expect(tester.sendTest).toBeEnabled()
    expect(hook.asked("/ok")).toBe(1)
  })
})

test.describe("pausing a destination", () => {
  test.beforeEach(async ({ page }) => {
    await signIn(page)
  })

  test("pauses it and resumes it, and says so", async ({ page }) => {
    const destination = await createDestination(page.request, `${NOWHERE}/pause`)
    await page.goto(pathOf(destination.id))
    const view = destinationPages(page)
    const paused = requestsTo(page, `/api/destinations/${destination.id}/pause`)
    const resumed = requestsTo(page, `/api/destinations/${destination.id}/resume`)
    await expect(view.badge).toHaveText("Active")

    await view.pause.click()

    await expect(view.toast).toContainText(`${destination.name} is paused.`)
    await expect(view.badge).toHaveText("Paused")
    await expect(view.warning).toBeVisible()
    await expect(view.resume).toBeVisible()
    expect(paused.map((request) => [request.method, request.body])).toEqual([["POST", null]])
    expect((await destinationOf(page.request, destination.id)).paused).toBe(true)

    await view.resume.click()

    await expect(view.toast.filter({ hasText: "resumed" })).toContainText(
      `${destination.name} is resumed.`
    )
    await expect(view.badge).toHaveText("Active")
    await expect(view.warning).toHaveCount(0)
    await expect(view.pause).toBeVisible()
    expect(resumed).toHaveLength(1)
    expect((await destinationOf(page.request, destination.id)).paused).toBe(false)
  })

  test("shows the list as it is now, without asking for it again by hand", async ({ page }) => {
    const destination = await createDestination(page.request, `${NOWHERE}/pause-list`)
    await page.goto("/destinations")
    const view = destinationPages(page)
    await expect(view.cell(destination.name, 2)).toHaveText("Active")
    await view.row(destination.name).getByRole("link", { name: destination.name }).click()

    await view.pause.click()
    await expect(view.badge).toHaveText("Paused")
    await shell(page).breadcrumbs.getByRole("link", { name: "Destinations" }).click()

    await expect(view.cell(destination.name, 2)).toHaveText("Paused")
  })

  test("leaves the settings as they were typed", async ({ page }) => {
    const destination = await createDestination(page.request, `${NOWHERE}/pause-typed`)
    await page.goto(pathOf(destination.id))
    const view = destinationPages(page)
    await expect(view.name).toHaveValue(destination.name)

    await view.name.fill("Typed before the pause")
    await view.pause.click()

    await expect(view.badge).toHaveText("Paused")
    await expect(view.name).toHaveValue("Typed before the pause")
    await expect(view.save).toBeEnabled()
  })

  test("shows what the API says when it refuses, and stays as it was", async ({ page }) => {
    const words = "The destination cannot be paused today."
    const destination = await createDestination(page.request, `${NOWHERE}/pause-refused`)
    await page.goto(pathOf(destination.id))
    const view = destinationPages(page)
    await refuse(page, `**/api/destinations/${destination.id}/pause`, "POST", words)

    await view.pause.click()

    await expect(view.toast).toContainText(words)
    await expect(view.badge).toHaveText("Active")
    await expect(view.pause).toBeEnabled()
    expect((await destinationOf(page.request, destination.id)).paused).toBe(false)
  })

  test("keeps its button off while the answer is on its way", async ({ page }) => {
    const destination = await createDestination(page.request, `${NOWHERE}/pause-slow`)
    const letGo = await holdBack(page, `**/api/destinations/${destination.id}/pause`)
    await page.goto(pathOf(destination.id))
    const view = destinationPages(page)
    const paused = requestsTo(page, `/api/destinations/${destination.id}/pause`)

    await view.pause.click()

    await expect(view.pause).toBeDisabled()
    expect(paused).toHaveLength(1)

    letGo()

    await expect(view.resume).toBeEnabled()
    expect(paused).toHaveLength(1)
  })
})

test.describe("the settings of a destination", () => {
  test.beforeEach(async ({ page }) => {
    await signIn(page)
  })

  test("show the destination as it is, and none of its secrets", async ({ page }) => {
    await page.goto(pathOf(stage.full.id))
    const form = destinationPages(page)

    await expect(form.name).toHaveValue(stage.full.name)
    await expect(form.url).toHaveValue(`${NOWHERE}/full`)
    await expect(form.field("URL")).toContainText(
      "Where Postfly sends the events. The deliveries that are sent from now on go there."
    )
    await expect(form.headerList.getByRole("listitem")).toHaveCount(2)
    await expect(form.known("X-Api-Key")).toBeVisible()
    await expect(form.known("X-Team")).toBeVisible()
    await expect(form.newValueOf("X-Api-Key")).toHaveValue("")
    await expect(form.newValueOf("X-Api-Key")).toHaveAttribute("placeholder", "Keeps its value")
    await expect(form.newValueOf("X-Api-Key")).toHaveAttribute("type", "password")
    await expect(form.secret).toHaveValue("")
    await expect(form.field("Signing secret")).toContainText(
      `Requests are signed. The secret ends in ${SIGNING_SECRET.slice(-4)}. ` +
        "Enter another one to replace it."
    )
    await expect(form.timeout).toHaveValue("2500")
    await expect(form.concurrency).toHaveValue("2")
    // What Postfly gives a new destination is not said of one that has its own.
    await expect(form.field("Timeout in milliseconds")).not.toContainText("if this is empty")
    const content = await page.content()
    for (const secret of [API_KEY, TEAM, SIGNING_SECRET]) {
      expect(content).not.toContain(secret)
    }
    // Nothing to save, and nothing to take back.
    await expect(form.save).toBeDisabled()
    await expect(form.discard).toHaveCount(0)
  })

  test("say of a destination without a signing secret that its requests are not signed", async ({
    page,
  }) => {
    await page.goto(pathOf(stage.plain.id))
    const form = destinationPages(page)

    await expect(form.field("Signing secret")).toContainText(
      "Requests are not signed. Enter a secret to sign them."
    )
    await expect(form.stopSigning).toHaveCount(0)
    await expect(form.headerList).toHaveCount(0)
  })

  test("send the field that was changed, and no other", async ({ page }) => {
    const destination = await createDestination(page.request, `${NOWHERE}/rename`, {
      headers: { "X-Api-Key": API_KEY },
      signingSecret: SIGNING_SECRET,
    })
    const name = unique("Renamed")
    await page.goto(pathOf(destination.id))
    const form = destinationPages(page)
    const sent = bodiesTo(page, `/api/destinations/${destination.id}`, "PATCH")
    await expect(form.name).toHaveValue(destination.name)

    await form.name.fill(name)
    await expect(form.discard).toBeVisible()
    await form.save.click()

    await expect(form.toast).toContainText("The changes are saved.")
    expect(sent()).toEqual([{ name }])
    // The page has the new name wherever it has the name.
    await expect(shell(page).heading).toHaveText(name)
    await expect(shell(page).breadcrumbs.getByRole("listitem")).toHaveText(["Destinations", name])
    await expect(form.name).toHaveValue(name)
    await expect(form.save).toBeDisabled()
    await expect(form.discard).toHaveCount(0)
    expect(await destinationOf(page.request, destination.id)).toMatchObject({
      name,
      url: `${NOWHERE}/rename`,
      headerNames: ["X-Api-Key"],
      signingSecretSet: true,
      timeoutMs: 10_000,
    })

    // And the list has it without being asked for it.
    await shell(page).breadcrumbs.getByRole("link", { name: "Destinations" }).click()

    await expect(form.row(name)).toBeVisible()
    await expect(form.row(destination.name)).toHaveCount(0)
  })

  test("send the URL and the numbers that were changed", async ({ page }) => {
    const destination = await createDestination(page.request, `${NOWHERE}/numbers`)
    await page.goto(pathOf(destination.id))
    const form = destinationPages(page)
    const sent = bodiesTo(page, `/api/destinations/${destination.id}`, "PATCH")
    await expect(form.timeout).toHaveValue("10000")

    await form.url.fill(`${NOWHERE}/elsewhere`)
    await form.timeout.fill("3000")
    await form.concurrency.fill("7")
    await form.save.click()

    await expect(form.toast).toContainText("The changes are saved.")
    expect(sent()).toEqual([{ url: `${NOWHERE}/elsewhere`, timeoutMs: 3000, maxConcurrency: 7 }])
    await expect(form.address).toHaveText(`${NOWHERE}/elsewhere`)
    await expect(form.timeout).toHaveValue("3000")
    await expect(form.concurrency).toHaveValue("7")
  })

  test("change headers one by one, and leave the others", async ({ page }) => {
    const hook = await startDestination()
    try {
      const destination = await createDestination(page.request, hook.url("/ok"), {
        headers: { "X-Api-Key": API_KEY, "X-Team": TEAM, "X-Stays": "as it was" },
      })
      await page.goto(pathOf(destination.id))
      const form = destinationPages(page)
      const sent = bodiesTo(page, `/api/destinations/${destination.id}`, "PATCH")
      await expect(form.headerList.getByRole("listitem")).toHaveCount(3)

      await form.newValueOf("X-Api-Key").fill("a-new-key")
      await form.removeHeader("X-Team").click()
      await expect(form.known("X-Team")).toContainText("Taken away when the changes are saved.")
      await form.addHeader.click()
      await form.addedName(1).fill("X-New")
      await form.addedValue(1).fill("new value")
      await form.save.click()

      await expect(form.toast).toContainText("The changes are saved.")
      expect(sent()).toEqual([
        { headers: { "X-Api-Key": "a-new-key", "X-Team": null, "X-New": "new value" } },
      ])
      // The form starts over with the headers as the API has them now.
      await expect(form.headerList.getByRole("listitem")).toHaveCount(3)
      await expect(form.known("X-Team")).toHaveCount(0)
      await expect(form.known("X-New")).toBeVisible()
      await expect(form.newValueOf("X-Api-Key")).toHaveValue("")

      // And a request to the destination has them.
      await form.sendTest.click()

      await expect(form.outcome).toContainText("Status 200")
      const [request] = hook.received("/ok")
      expect(request?.headers["x-api-key"]).toBe("a-new-key")
      expect(request?.headers["x-new"]).toBe("new value")
      expect(request?.headers["x-stays"]).toBe("as it was")
      expect(request?.headers).not.toHaveProperty("x-team")
    } finally {
      await hook.close()
    }
  })

  test("keep a header that was to be taken away, and have nothing to save then", async ({
    page,
  }) => {
    await page.goto(pathOf(stage.full.id))
    const form = destinationPages(page)
    await expect(form.known("X-Team")).toBeVisible()

    await form.removeHeader("X-Team").click()
    await expect(form.save).toBeEnabled()
    await form.keepHeader("X-Team").click()

    await expect(form.newValueOf("X-Team")).toBeVisible()
    await expect(form.save).toBeDisabled()
  })

  test("say when a header that is added has the name of another one that is added", async ({
    page,
  }) => {
    await page.goto(pathOf(stage.full.id))
    const form = destinationPages(page)
    const sent = bodiesTo(page, `/api/destinations/${stage.full.id}`, "PATCH")
    await expect(form.known("X-Team")).toBeVisible()

    await form.newValueOf("X-Team").fill("another team")
    await form.addHeader.click()
    await form.addedName(1).fill("X-Team")
    await form.addedValue(1).fill("a third team")
    await form.save.click()

    await expect(form.headers.getByRole("alert")).toHaveText(twice("X-Team"))
    expect(sent()).toEqual([])
    await form.discard.click()
  })

  test("stop signing, or sign with another secret", async ({ page }) => {
    const hook = await startDestination()
    try {
      const destination = await createDestination(page.request, hook.url("/ok"), {
        signingSecret: SIGNING_SECRET,
      })
      const other = "another-signing-secret-Wd5z"
      await page.goto(pathOf(destination.id))
      const form = destinationPages(page)
      const sent = bodiesTo(page, `/api/destinations/${destination.id}`, "PATCH")

      // A secret that was typed first is not sent in the place of the end of the signing.
      await form.secret.fill("typed-before-the-stop")
      await form.stopSigning.click()

      await expect(form.secret).toBeDisabled()
      await expect(form.secret).toHaveValue("")
      await expect(form.field("Signing secret")).toContainText(
        "Requests are not signed once the changes are saved."
      )
      await form.keepSigning.click()
      await expect(form.save).toBeDisabled()
      await form.stopSigning.click()
      await form.save.click()

      await expect(form.toast).toContainText("The changes are saved.")
      expect(sent()).toEqual([{ signingSecret: null }])
      await expect(form.field("Signing secret")).toContainText("Requests are not signed.")
      await expect(form.stopSigning).toHaveCount(0)
      await form.sendTest.click()
      await expect(form.outcome).toContainText("Status 200")
      expect(hook.received("/ok")[0]?.headers).not.toHaveProperty("postfly-signature")

      await form.secret.fill(other)
      await form.save.click()

      await expect(form.field("Signing secret")).toContainText(
        "Requests are signed. The secret ends in Wd5z."
      )
      expect(sent()[1]).toEqual({ signingSecret: other })
      await form.sendTest.click()
      await expect.poll(() => hook.received("/ok").length).toBe(2)
      expectSignedWith(hook.received("/ok")[1] ?? { headers: {}, body: "" }, other)
    } finally {
      await hook.close()
    }
  })

  test("keep nothing of the secrets that were typed, once they are saved or taken back", async ({
    page,
  }) => {
    const destination = await createDestination(page.request, `${NOWHERE}/forget`, {
      headers: { "X-Api-Key": API_KEY },
    })
    const savedValue = "saved-header-value-Hn41q"
    const savedSecret = "saved-signing-secret-Tc09e"
    const takenBack = "taken-back-header-value-Ys72k"
    const takenBackSecret = "taken-back-signing-secret-Ub83f"
    await page.goto(pathOf(destination.id))
    const form = destinationPages(page)

    await form.newValueOf("X-Api-Key").fill(savedValue)
    await form.secret.fill(savedSecret)
    expect(await inMemory(page, savedValue)).toBe(true)
    expect(await inMemory(page, savedSecret)).toBe(true)
    await form.save.click()

    await expect(form.toast).toContainText("The changes are saved.")
    await expect(form.secret).toHaveValue("")
    await expect.poll(() => inMemory(page, savedValue)).toBe(false)
    await expect.poll(() => inMemory(page, savedSecret)).toBe(false)

    await form.addHeader.click()
    await form.addedName(1).fill("X-Token")
    await form.addedValue(1).fill(takenBack)
    await form.secret.fill(takenBackSecret)
    expect(await inMemory(page, takenBack)).toBe(true)
    await form.discard.click()

    await expect(form.secret).toHaveValue("")
    await expect(form.added(1)).toHaveCount(0)
    await expect.poll(() => inMemory(page, takenBack)).toBe(false)
    await expect.poll(() => inMemory(page, takenBackSecret)).toBe(false)
  })

  test("take back what was typed, and send nothing", async ({ page }) => {
    await page.goto(pathOf(stage.full.id))
    const form = destinationPages(page)
    const sent = bodiesTo(page, `/api/destinations/${stage.full.id}`, "PATCH")
    await expect(form.name).toHaveValue(stage.full.name)

    await form.name.fill("Something else")
    await form.url.fill(`${NOWHERE}/something-else`)
    await form.removeHeader("X-Team").click()
    await form.newValueOf("X-Api-Key").fill("never-sent")
    await form.addHeader.click()
    await form.stopSigning.click()
    await form.timeout.fill("100")
    await expect(form.save).toBeEnabled()
    await form.discard.click()

    await expect(form.name).toHaveValue(stage.full.name)
    await expect(form.url).toHaveValue(`${NOWHERE}/full`)
    await expect(form.headerList.getByRole("listitem")).toHaveCount(2)
    await expect(form.newValueOf("X-Team")).toBeVisible()
    await expect(form.newValueOf("X-Api-Key")).toHaveValue("")
    await expect(form.stopSigning).toBeVisible()
    await expect(form.secret).toBeEnabled()
    await expect(form.timeout).toHaveValue("2500")
    await expect(form.save).toBeDisabled()
    await expect(form.discard).toHaveCount(0)
    expect(sent()).toEqual([])
  })

  test("have nothing to save when what was typed is what the destination has", async ({ page }) => {
    await page.goto(pathOf(stage.plain.id))
    const form = destinationPages(page)
    await expect(form.name).toHaveValue(stage.plain.name)

    await form.name.fill("Something else")
    await expect(form.save).toBeEnabled()
    await form.name.fill(stage.plain.name)
    await form.addHeader.click()

    // An added row with nothing in it is no change either.
    await expect(form.save).toBeDisabled()
    await expect(form.discard).toBeVisible()
  })

  test("show what the API says at the field that it names, and keep what was typed", async ({
    page,
  }) => {
    const destination = await createDestination(page.request, `${NOWHERE}/refused`)
    await page.goto(pathOf(destination.id))
    const form = destinationPages(page)
    await expect(form.timeout).toHaveValue("10000")

    await form.timeout.fill("50")
    const refusal = await refusalOf(page, "PATCH", () => form.save.click())

    expect(refusal.details.field).toBe("timeoutMs")
    await expect(form.field("Timeout in milliseconds").getByRole("alert")).toHaveText(
      refusal.message
    )
    await expect(form.timeout).toHaveAttribute("aria-invalid", "true")
    await expect(form.timeout).toHaveValue("50")
    await expect(form.refusals).toHaveCount(1)
    await expect(form.toast).toHaveCount(0)
    await expect(form.save).toBeEnabled()

    await form.discard.click()

    await expect(form.refusals).toHaveCount(0)
    await expect(form.timeout).toHaveValue("10000")
    await expect(form.timeout).not.toHaveAttribute("aria-invalid")
  })

  test("show below the fields what the API says about no field of the screen", async ({ page }) => {
    const destination = await createDestination(page.request, `${NOWHERE}/below`)
    await page.goto(pathOf(destination.id))
    const form = destinationPages(page)
    await expect(form.name).toHaveValue(destination.name)
    // The pause has buttons of its own, and no field in the settings.
    await refuse(
      page,
      `**/api/destinations/${destination.id}`,
      "PATCH",
      "It cannot be paused now.",
      "paused"
    )

    await form.name.fill("Something else")
    await form.save.click()

    await expect(form.refusals).toHaveText(["It cannot be paused now."])
    await expect(
      page.getByRole("main").locator('[data-slot="field"]').getByRole("alert")
    ).toHaveCount(0)
    await expect(form.name).toHaveValue("Something else")
  })

  test("say when Postfly could not be reached, and save at the next try", async ({ page }) => {
    const destination = await createDestination(page.request, `${NOWHERE}/late`)
    const name = unique("Late")
    await page.goto(pathOf(destination.id))
    const form = destinationPages(page)
    await expect(form.name).toHaveValue(destination.name)
    await page.route(`**/api/destinations/${destination.id}`, (route) =>
      route.request().method() === "PATCH" ? route.abort() : route.continue()
    )

    await form.name.fill(name)
    await form.save.click()

    await expect(form.refusals).toContainText(UNREACHABLE)
    await expect(form.name).toHaveValue(name)

    await page.unroute(`**/api/destinations/${destination.id}`)
    await form.save.click()

    await expect(shell(page).heading).toHaveText(name)
    await expect(form.refusals).toHaveCount(0)
  })

  test("leave what somebody else changed meanwhile", async ({ page }) => {
    const destination = await createDestination(page.request, `${NOWHERE}/meanwhile`)
    const theirs = unique("Theirs")
    await page.goto(pathOf(destination.id))
    const form = destinationPages(page)
    const sent = bodiesTo(page, `/api/destinations/${destination.id}`, "PATCH")
    await expect(form.name).toHaveValue(destination.name)

    await form.concurrency.fill("9")
    await send(page.request, "PATCH", `/api/destinations/${destination.id}`, { name: theirs })
    await comeBack(page)
    // The page knows of the other change, and the form has what was there when the typing began.
    await expect(shell(page).heading).toHaveText(theirs)
    await expect(form.name).toHaveValue(destination.name)
    await form.save.click()

    await expect(form.toast).toContainText("The changes are saved.")
    expect(sent()).toEqual([{ maxConcurrency: 9 }])
    expect(await destinationOf(page.request, destination.id)).toMatchObject({
      name: theirs,
      maxConcurrency: 9,
    })
    await expect(form.name).toHaveValue(theirs)
  })

  test("take every header away when the API cannot read them", async ({ page }) => {
    const destination = await createDestination(page.request, `${NOWHERE}/unreadable`, {
      headers: { "X-Api-Key": API_KEY },
    })
    const real = await destinationOf(page.request, destination.id)
    await page.route(`**/api/destinations/${destination.id}`, (route) =>
      route.request().method() === "GET"
        ? route.fulfill({ json: { ...real, headerNames: null } })
        : route.continue()
    )
    await page.goto(pathOf(destination.id))
    const form = destinationPages(page)
    const sent = bodiesTo(page, `/api/destinations/${destination.id}`, "PATCH")

    await expect(form.headers).toContainText("Postfly cannot read the headers of this destination")
    await expect(form.headerList).toHaveCount(0)
    await expect(form.addHeader).toHaveCount(0)
    await expect(form.save).toBeDisabled()

    await form.takeAllAway.click()

    await expect(form.headers).toContainText(
      "All headers are taken away when the changes are saved."
    )
    await form.keepThem.click()
    await expect(form.save).toBeDisabled()
    await form.takeAllAway.click()
    await form.save.click()

    await expect(form.toast).toContainText("The changes are saved.")
    expect(sent()).toEqual([{ headers: null }])
    expect((await destinationOf(page.request, destination.id)).headerNames).toEqual([])
    // The form has what the API answered: no headers, and the way to add one.
    await expect(form.addHeader).toBeVisible()
  })

  test("keep their button off while the answer is on its way", async ({ page }) => {
    const destination = await createDestination(page.request, `${NOWHERE}/slow`)
    const name = unique("Slow")
    await page.goto(pathOf(destination.id))
    const form = destinationPages(page)
    const sent = bodiesTo(page, `/api/destinations/${destination.id}`, "PATCH")
    await expect(form.name).toHaveValue(destination.name)
    const letGo = await holdBackOf(page, `**/api/destinations/${destination.id}`, "PATCH")

    await form.name.fill(name)
    await form.save.click()

    await expect(form.save).toBeDisabled()
    await form.name.press("Enter")
    expect(sent()).toHaveLength(1)

    letGo()

    await expect(shell(page).heading).toHaveText(name)
    expect(sent()).toHaveLength(1)
  })

  test("are sent with the key that sends a form", async ({ page }) => {
    const destination = await createDestination(page.request, `${NOWHERE}/enter`)
    const name = unique("Typed")
    await page.goto(pathOf(destination.id))
    const form = destinationPages(page)
    await expect(form.name).toHaveValue(destination.name)

    await form.name.fill(name)
    await form.name.press("Enter")

    await expect(shell(page).heading).toHaveText(name)
  })

  test("are those of the destination of the address, and nothing of another one", async ({
    page,
  }) => {
    // From one destination to another without a new page, as a link of the app leads there.
    const goTo = (destination: Destination) =>
      page.evaluate((path) => window.history.pushState(null, "", path), pathOf(destination.id))
    // The page knows the other destination already, so nothing waits in between.
    await page.goto(pathOf(stage.paused.id))
    const form = destinationPages(page)
    await expect(form.name).toHaveValue(stage.paused.name)
    await goTo(stage.full)
    await expect(form.name).toHaveValue(stage.full.name)
    const sent = bodiesTo(page, `/api/destinations/${stage.paused.id}`, "PATCH")

    await form.name.fill("Typed for another destination")
    await form.newValueOf("X-Api-Key").fill("typed for another destination")
    await goTo(stage.paused)

    await expect(shell(page).heading).toHaveText(stage.paused.name)
    await expect(form.name).toHaveValue(stage.paused.name)
    await expect(form.headerList).toHaveCount(0)
    await expect(form.save).toBeDisabled()
    await expect(form.discard).toHaveCount(0)
    expect(sent()).toEqual([])
  })
})

test.describe("deleting a destination", () => {
  test.beforeEach(async ({ page }) => {
    await signIn(page)
  })

  const deletions = (page: Page, destination: Destination) => {
    const sent = requestsTo(page, `/api/destinations/${destination.id}`)
    return () => sent.filter((request) => request.method === "DELETE").length
  }

  test("is asked for first, and not done when the question is called off", async ({ page }) => {
    const destination = await createDestination(page.request, `${NOWHERE}/ask`)
    await page.goto(pathOf(destination.id))
    const view = destinationPages(page)
    const deleted = deletions(page, destination)

    await expect(page.getByRole("main")).toContainText(
      "A destination that a connection uses cannot be deleted. Delete its connections first."
    )
    await view.remove.click()

    await expect(view.deleteDialog).toContainText(`Delete ${destination.name}?`)
    await expect(view.deleteDialog).toContainText("Nothing brings them back.")

    await view.deleteDialog.getByRole("button", { name: "Cancel" }).click()

    await expect(view.deleteDialog).toHaveCount(0)
    expect(deleted()).toBe(0)
    expect((await destinationOf(page.request, destination.id)).name).toBe(destination.name)
    await expect(page).toHaveURL(pathOf(destination.id))
  })

  test("is not done by a click next to the question, or by the key that closes it", async ({
    page,
  }) => {
    const destination = await createDestination(page.request, `${NOWHERE}/next-to`)
    await page.goto(pathOf(destination.id))
    const view = destinationPages(page)
    const deleted = deletions(page, destination)

    await view.remove.click()
    await expect(view.deleteDialog).toBeVisible()
    await page.mouse.click(5, 5)

    await expect(view.deleteDialog).toBeVisible()

    await page.keyboard.press("Escape")

    await expect(view.deleteDialog).toHaveCount(0)
    expect(deleted()).toBe(0)
  })

  test("takes the destination away, and leads to the list", async ({ page }) => {
    const destination = await createDestination(page.request, `${NOWHERE}/delete`)
    await page.goto(pathOf(destination.id))
    const view = destinationPages(page)
    await expect(shell(page).heading).toHaveText(destination.name)
    const asked = requestsTo(page, `/api/destinations/${destination.id}`)

    await view.remove.click()
    await view.confirmDelete.click()

    await expect(page).toHaveURL(/\/destinations$/)
    await expect(view.toast).toContainText(`${destination.name} is deleted.`)
    await expect(view.row(stage.plain.name)).toBeVisible()
    await expect(view.row(destination.name)).toHaveCount(0)
    await expect(view.problem).toHaveCount(0)
    expect((await page.request.get(`/api/destinations/${destination.id}`)).status()).toBe(404)
    // Nothing asked for the destination after it was gone.
    expect(asked.map((request) => request.method)).toEqual(["DELETE"])
  })

  test("is refused while a connection uses the destination, in the words of the API", async ({
    page,
  }) => {
    const destination = await createDestination(page.request, `${NOWHERE}/in-use`)
    const connection = await createConnection(
      page.request,
      await createSource(page.request),
      destination
    )
    await page.goto(pathOf(destination.id))
    const view = destinationPages(page)
    await expect(shell(page).heading).toHaveText(destination.name)

    await view.remove.click()
    const refusal = await refusalOf(page, "DELETE", () => view.confirmDelete.click())

    expect(refusal.code).toBe("destination_in_use")
    await expect(view.deleteDialog.getByRole("alert")).toHaveText(refusal.message)
    await expect(view.confirmDelete).toBeEnabled()
    await expect(page).toHaveURL(pathOf(destination.id))
    await expect(view.toast).toHaveCount(0)

    // What was said about the last try is not there for the next question.
    await view.deleteDialog.getByRole("button", { name: "Cancel" }).click()
    await send(page.request, "DELETE", `/api/connections/${connection.id}`)
    await view.remove.click()

    await expect(view.deleteDialog).toContainText(`Delete ${destination.name}?`)
    await expect(view.deleteDialog.getByRole("alert")).toHaveCount(0)

    await view.confirmDelete.click()

    await expect(page).toHaveURL(/\/destinations$/)
    await expect(view.row(destination.name)).toHaveCount(0)
  })

  test("leaves nothing of the destination for the way back to its page", async ({ page }) => {
    const destination = await createDestination(page.request, `${NOWHERE}/way-back`)
    await page.goto(pathOf(destination.id))
    const view = destinationPages(page)
    await expect(shell(page).heading).toHaveText(destination.name)
    await view.remove.click()
    await view.confirmDelete.click()
    await expect(page).toHaveURL(/\/destinations$/)
    await expect(view.row(stage.plain.name)).toBeVisible()
    const letGo = await holdBack(page, `**/api/destinations/${destination.id}`)

    await page.goBack()

    // Not the destination as the page had it last: it is asked for, and the API knows of none.
    await expect(view.loading).toBeVisible()
    await expect(page.getByRole("main")).not.toContainText(destination.name)
    await expect(shell(page).breadcrumbs.getByRole("listitem")).toHaveText([
      "Destinations",
      shortId(destination.id),
    ])

    letGo()

    await expect(view.problem).toContainText("There is no destination with this id.")
  })

  test("keeps its button off while the answer is on its way", async ({ page }) => {
    const destination = await createDestination(page.request, `${NOWHERE}/slow-delete`)
    await page.goto(pathOf(destination.id))
    const view = destinationPages(page)
    const deleted = deletions(page, destination)
    await expect(shell(page).heading).toHaveText(destination.name)
    const letGo = await holdBackOf(page, `**/api/destinations/${destination.id}`, "DELETE")

    await view.remove.click()
    await view.confirmDelete.click()

    await expect(view.confirmDelete).toBeDisabled()
    expect(deleted()).toBe(1)

    letGo()

    await expect(page).toHaveURL(/\/destinations$/)
    expect(deleted()).toBe(1)
  })
})

test.describe("a visitor who is sent to the sign-in page from a destination", () => {
  test("is back at the destination after the sign-in", async ({ page }) => {
    await page.goto(pathOf(stage.full.id))
    await expect(page).toHaveURL(/\/login\?next=/)
    expect(new URL(page.url()).searchParams.get("next")).toBe(pathOf(stage.full.id))

    const form = authPage(page)
    await form.email.fill(ADMIN.email)
    await form.password.fill(ADMIN.password)
    await form.login.click()

    await expect(page).toHaveURL(pathOf(stage.full.id))
    await expect(shell(page).heading).toHaveText(stage.full.name)
  })

  test("is back at the form of a new destination after the sign-in", async ({ page }) => {
    await page.goto("/destinations/new")
    await expect(page).toHaveURL(/\/login\?next=\/destinations\/new$/)

    const form = authPage(page)
    await form.email.fill(ADMIN.email)
    await form.password.fill(ADMIN.password)
    await form.login.click()

    await expect(page).toHaveURL(/\/destinations\/new$/)
    await expect(destinationPages(page).create).toBeVisible()
  })
})
