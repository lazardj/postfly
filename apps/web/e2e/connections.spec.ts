import { randomUUID } from "node:crypto"

import { expect, type Page, test } from "@playwright/test"

import { ADMIN, send, signIn } from "./support/admin"
import { authPage, bodiesTo, holdBack, refusalOf, refuse, requestsTo } from "./support/auth"
import { comeBack, scrollsSideways } from "./support/browser"
import {
  allConnections,
  connectionOf,
  connectionPages,
  DEFAULT_POLICY,
  type Rule,
} from "./support/connections"
import {
  createConnection,
  createDestination,
  createSource,
  deliveryStates,
  type Source,
  sendWebhook,
  startDestination,
  unique,
} from "./support/data"
import { contrastOf } from "./support/events"
import { shell } from "./support/shell"

const UNREACHABLE = "Postfly could not be reached."
/** Where nothing answers: a destination that the tests do not send to. */
const NOWHERE = "http://127.0.0.1:9"

interface Destination {
  id: string
  name: string
}

/** A rule that the form cannot show: its list has a text and a number. */
const KEPT: Rule = { path: "$.tags", op: "in", value: ["a", 1] }

/** What the tests of this file look at and leave as it is. It is made once, through the API. */
interface Stage {
  shop: Source
  billing: Destination
  archive: Destination
  /** A connection with a name, one rule and Postfly's retry policy. */
  named: { id: string; name: string }
  /** A connection without a name and rules, which is not enabled. */
  unnamed: { id: string }
  /** A connection with a rule of every kind, the one that the form cannot show, and retries. */
  rich: { id: string; name: string }
}

/** The rules of the rich connection, as it was made: one of each kind that the form shows. */
const RICH_RULES: Rule[] = [
  { path: "$.type", op: "eq", value: "invoice.paid" },
  { path: "$.amount", op: "gte", value: 1000 },
  { header: "X-GitHub-Event", op: "in", value: ["push", "release"] },
  { path: "$.customer.id", op: "exists" },
  KEPT,
]

const RICH_POLICY = { maxAttempts: 3, schedule: ["5s", "1m"], jitter: 0, retryOn4xx: true }

let stage: Stage

test.beforeAll(async ({ playwright, baseURL }) => {
  const request = await playwright.request.newContext({ baseURL })
  await send(request, "POST", "/api/auth/login", ADMIN)
  const shop = await createSource(request, { name: unique("Shop") })
  const billing = await createDestination(request, `${NOWHERE}/billing`, {
    name: unique("Billing"),
  })
  const archive = await createDestination(request, `${NOWHERE}/archive`, {
    name: unique("Archive"),
  })
  const namedName = unique("Paid invoices")
  const richName = unique("Rich")
  stage = {
    shop,
    billing,
    archive,
    named: {
      ...(await createConnection(request, shop, billing, {
        name: namedName,
        filterRules: [{ path: "$.type", op: "eq", value: "invoice.paid" }],
      })),
      name: namedName,
    },
    unnamed: await createConnection(request, shop, archive, { enabled: false }),
    rich: {
      ...(await createConnection(request, shop, billing, {
        name: richName,
        filterRules: RICH_RULES,
        retryPolicy: RICH_POLICY,
      })),
      name: richName,
    },
  }
  await request.dispose()
})

const pathOf = (id: string) => `/connections/view?id=${id}`

/** An id as the pages write it until they know the name of its thing. */
const shortId = (id: string) => `${id.slice(0, 8)}…${id.slice(-4)}`

/** The id of the connection that the address of the page names. */
const idInAddress = (page: Page) => new URL(page.url()).searchParams.get("id") ?? ""

/** What a connection without a name is called. */
const endsOf = (source: { name: string }, destination: { name: string }) =>
  `${source.name} → ${destination.name}`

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

/** Makes a source and a destination of its own for a test, so that it changes nothing else. */
async function endsFor(page: Page) {
  const source = await createSource(page.request, { name: unique("From") })
  const destination = await createDestination(page.request, `${NOWHERE}/to`, {
    name: unique("To"),
  })
  return { source, destination }
}

/** Makes a connection of its own for a test. */
async function connectionFor(page: Page, more: Record<string, unknown> = {}) {
  const { source, destination } = await endsFor(page)
  const name = unique("Connection")
  const made = await createConnection(page.request, source, destination, { name, ...more })
  return { ...made, name, source, destination }
}

test.describe("the list of connections", () => {
  test.beforeEach(async ({ page }) => {
    await signIn(page)
  })

  test("has every connection of the API, in its order", async ({ page }) => {
    await page.goto("/connections")
    const list = connectionPages(page)

    await expect(list.table.getByRole("columnheader")).toHaveText([
      "Name",
      "Source",
      "Destination",
      "Filter",
      "Status",
    ])
    await expect(list.row(stage.rich.name)).toBeVisible()
    await expect(list.names).toHaveCount((await allConnections(page.request)).length)
    await expect(shell(page).heading).toHaveText("Connections")
    await expect(page).toHaveTitle("Connections · Postfly")
    await expect(shell(page).current).toHaveText("Connections")
  })

  test("says of a connection where it goes, which events it passes, and whether it does", async ({
    page,
  }) => {
    await page.goto("/connections")
    const { cell } = connectionPages(page)
    const unnamed = endsOf(stage.shop, stage.archive)

    await expect(cell(stage.named.name, 1)).toHaveText(stage.shop.name)
    await expect(cell(stage.named.name, 2)).toHaveText(stage.billing.name)
    await expect(cell(stage.named.name, 3)).toHaveText("1 rule")
    await expect(cell(stage.named.name, 4)).toHaveText("Enabled")
    await expect(cell(stage.rich.name, 3)).toHaveText("5 rules")
    // A connection without a name is called by its ends.
    await expect(cell(unnamed, 3)).toHaveText("All events")
    await expect(cell(unnamed, 4)).toHaveText("Disabled")
  })

  test("leads to the page of a connection, of its source and of its destination", async ({
    page,
  }) => {
    await page.goto("/connections")
    const list = connectionPages(page)

    await list.row(stage.named.name).getByRole("link", { name: stage.named.name }).click()

    await expect(page).toHaveURL(pathOf(stage.named.id))
    await expect(shell(page).heading).toHaveText(stage.named.name)

    await page.goBack()
    await list.row(stage.named.name).getByRole("link", { name: stage.shop.name }).click()

    await expect(page).toHaveURL(`/sources/view?id=${stage.shop.id}`)

    await page.goBack()
    await list.row(stage.named.name).getByRole("link", { name: stage.billing.name }).click()

    await expect(page).toHaveURL(`/destinations/view?id=${stage.billing.id}`)
  })

  test("leads to the form of a new connection", async ({ page }) => {
    await page.goto("/connections")

    await connectionPages(page).newConnection.click()

    await expect(page).toHaveURL(/\/connections\/new$/)
    await expect(shell(page).heading).toHaveText("New connection")
  })

  test("says that there are no connections yet, with the way to the first one", async ({
    page,
  }) => {
    await page.route("**/api/connections", (route) => route.fulfill({ json: { items: [] } }))
    await page.goto("/connections")
    const list = connectionPages(page)

    await expect(list.nothing).toContainText("No connections yet")
    await expect(list.table).toHaveCount(0)

    await list.nothing.getByRole("link", { name: "New connection" }).click()

    await expect(page).toHaveURL(/\/connections\/new$/)
  })

  test("has gray bars until the connections are there", async ({ page }) => {
    const letGo = await holdBack(page, "**/api/connections")
    await page.goto("/connections")
    const list = connectionPages(page)

    await expect(list.loadingList).toBeVisible()
    await expect(list.table).toHaveCount(0)
    await expect(list.newConnection).toBeVisible()

    letGo()

    await expect(list.row(stage.named.name)).toBeVisible()
    await expect(list.loadingList).toHaveCount(0)
  })

  test("says when the connections could not be loaded, and tries again", async ({ page }) => {
    await page.route("**/api/connections", (route) => route.abort())
    await page.goto("/connections")
    const list = connectionPages(page)

    await expect(list.problem).toContainText(UNREACHABLE, { timeout: 15_000 })
    await expect(list.table).toHaveCount(0)

    await page.unroute("**/api/connections")
    await list.problem.getByRole("button", { name: "Try again" }).click()

    await expect(list.row(stage.named.name)).toBeVisible()
    await expect(list.problem).toHaveCount(0)
  })

  test("calls an end by its short id until its name is there", async ({ page }) => {
    const letGo = await holdBack(page, "**/api/sources")
    await page.goto("/connections")
    const { cell } = connectionPages(page)

    await expect(cell(stage.named.name, 1)).toHaveText(shortId(stage.shop.id))

    letGo()

    await expect(cell(stage.named.name, 1)).toHaveText(stage.shop.name)
  })

  test("is narrowed to the connections of a source by its address, and says so", async ({
    page,
  }) => {
    const { source, destination } = await endsFor(page)
    const name = unique("Of the source")
    await createConnection(page.request, source, destination, { name })
    await page.goto(`/connections?source=${source.id}`)
    const list = connectionPages(page)

    await expect(list.names).toHaveText([name])
    await expect(page.getByRole("main")).toContainText(
      `The connections of the source ${source.name}.`
    )
    await expect(
      page.getByText("The connections of the source").getByRole("link", { name: source.name })
    ).toHaveAttribute("href", `/sources/view?id=${source.id}`)
    // A new connection starts with the source.
    await expect(list.newConnection).toHaveAttribute("href", `/connections/new?source=${source.id}`)

    await list.showAll.click()

    await expect(page).toHaveURL(/\/connections$/)
    await expect(list.row(stage.named.name)).toBeVisible()
    await expect(list.showAll).toHaveCount(0)
  })

  test("is narrowed to the connections to a destination, and to both ends", async ({ page }) => {
    await page.goto(`/connections?destination=${stage.archive.id}`)
    const list = connectionPages(page)

    await expect(list.names).toHaveText([endsOf(stage.shop, stage.archive)])
    await expect(page.getByRole("main")).toContainText(
      `The connections to the destination ${stage.archive.name}.`
    )

    await page.goto(`/connections?source=${stage.shop.id}&destination=${stage.billing.id}`)

    await expect(list.names).toHaveText([stage.named.name, stage.rich.name])
    await expect(page.getByRole("main")).toContainText(
      `The connections from ${stage.shop.name} to ${stage.billing.name}.`
    )
    await expect(list.newConnection).toHaveAttribute(
      "href",
      `/connections/new?source=${stage.shop.id}&destination=${stage.billing.id}`
    )
  })

  test("says when a source has no connections, with the way to one", async ({ page }) => {
    const source = await createSource(page.request, { name: unique("Alone") })
    await page.goto(`/connections?source=${source.id}`)
    const list = connectionPages(page)

    await expect(list.nothing).toContainText("No connections here")

    await list.nothing.getByRole("link", { name: "New connection" }).click()

    await expect(page).toHaveURL(`/connections/new?source=${source.id}`)
  })

  test("shows what the API says about what it is narrowed to", async ({ page }) => {
    const answer = await page.request.get("/api/connections?source=not-an-id")
    const { error } = (await answer.json()) as { error: { message: string } }
    await page.goto("/connections?source=not-an-id")
    const list = connectionPages(page)

    await expect(list.problem).toContainText(error.message)
    await expect(list.problem.getByRole("button", { name: "Try again" })).toHaveCount(0)
    await expect(list.table).toHaveCount(0)
  })

  test("is the way from the page of a source and of a destination to their connections", async ({
    page,
  }) => {
    const list = connectionPages(page)
    await page.goto(`/sources/view?id=${stage.shop.id}`)

    await page.getByRole("main").getByRole("link", { name: "Its connections", exact: true }).click()

    await expect(page).toHaveURL(`/connections?source=${stage.shop.id}`)
    await expect(list.row(stage.named.name)).toBeVisible()

    await page.goto(`/destinations/view?id=${stage.archive.id}`)
    await page.getByRole("main").getByRole("link", { name: "Its connections", exact: true }).click()

    await expect(page).toHaveURL(`/connections?destination=${stage.archive.id}`)
    await expect(list.names).toHaveText([endsOf(stage.shop, stage.archive)])

    // The connections that keep a destination from being deleted are a link away.
    await page.goBack()
    await page.getByRole("main").getByRole("link", { name: "its connections", exact: true }).click()

    await expect(page).toHaveURL(`/connections?destination=${stage.archive.id}`)
  })

  test("fits a phone, with names that are long", async ({ page }) => {
    await connectionFor(page, { name: `A connection with a long name ${"x".repeat(60)}` })
    await page.setViewportSize({ width: 390, height: 844 })
    await page.goto(`/connections?source=${stage.shop.id}`)
    const list = connectionPages(page)

    await expect(list.row(stage.named.name)).toBeVisible()
    expect(await scrollsSideways(page)).toBe(false)
  })
})

test.describe("the form of a new connection", () => {
  test.beforeEach(async ({ page }) => {
    await signIn(page)
  })

  test("starts with nothing chosen, no rules, and the retries that Postfly gives", async ({
    page,
  }) => {
    await page.goto("/connections/new")
    const form = connectionPages(page)

    await expect(form.chosen(form.source)).toHaveText("Choose a source")
    await expect(form.chosen(form.destination)).toHaveText("Choose a destination")
    await expect(form.name).toHaveValue("")
    await expect(form.rulesOf).toHaveCount(0)
    await expect(form.rules).toContainText("No rules: every event goes.")
    await expect(form.maxAttempts).toHaveValue("8")
    await expect(form.schedule).toHaveValue("10s, 30s, 2m, 10m, 1h, 6h, 12h")
    await expect(form.jitter).toHaveValue("0.2")
    await expect(form.retryOn4xx).not.toBeChecked()
    await expect(form.enabled).toBeChecked()
    await expect(shell(page).breadcrumbs.getByRole("listitem")).toHaveText([
      "Connections",
      "New connection",
    ])
    await expect(page).toHaveTitle("New connection · Postfly")
    await expect(shell(page).current).toHaveText("Connections")
  })

  test("creates a connection from a source and a destination, and shows its page", async ({
    page,
  }) => {
    const { source, destination } = await endsFor(page)
    await page.goto("/connections/new")
    const form = connectionPages(page)
    const sent = bodiesTo(page, "/api/connections", "POST")

    await form.choose(form.source, source.name)
    await form.choose(form.destination, destination.name)
    await form.create.click()

    await expect(page).toHaveURL(/\/connections\/view\?id=/)
    await expect(shell(page).heading).toHaveText(endsOf(source, destination))
    await expect(form.toast).toContainText("The connection is created.")
    expect(sent()).toEqual([
      {
        sourceId: source.id,
        destinationId: destination.id,
        retryPolicy: DEFAULT_POLICY,
        enabled: true,
      },
    ])
    expect(await connectionOf(page.request, idInAddress(page))).toMatchObject({
      sourceId: source.id,
      destinationId: destination.id,
      name: null,
      filterRules: [],
      retryPolicy: DEFAULT_POLICY,
      enabled: true,
    })
    await expect(form.badge).toHaveText("Enabled")

    await shell(page).breadcrumbs.getByRole("link", { name: "Connections" }).click()

    await expect(form.row(endsOf(source, destination))).toBeVisible()
  })

  test("starts with the source and the destination that its address names", async ({ page }) => {
    const { source, destination } = await endsFor(page)
    await page.goto(`/connections?source=${source.id}`)
    const form = connectionPages(page)

    // The source has no connections, so the list has a way to the first one too.
    await form.nothing.getByRole("link", { name: "New connection" }).click()

    await expect(page).toHaveURL(`/connections/new?source=${source.id}`)
    await expect(form.chosen(form.source)).toHaveText(source.name)
    await expect(form.chosen(form.destination)).toHaveText("Choose a destination")

    await page.goto(`/connections/new?source=${source.id}&destination=${destination.id}`)

    await expect(form.chosen(form.source)).toHaveText(source.name)
    await expect(form.chosen(form.destination)).toHaveText(destination.name)
  })

  test("has gray bars for the sources and the destinations until they are there", async ({
    page,
  }) => {
    const { source, destination } = await endsFor(page)
    const letSourcesGo = await holdBack(page, "**/api/sources")
    const letDestinationsGo = await holdBack(page, "**/api/destinations")
    await page.goto(`/connections/new?source=${source.id}&destination=${destination.id}`)
    const form = connectionPages(page)

    await expect(form.loadingSources).toBeVisible()
    await expect(form.loadingDestinations).toBeVisible()
    await expect(form.source).toHaveCount(0)
    await expect(form.destination).toHaveCount(0)
    await expect(form.name).toBeVisible()

    letSourcesGo()

    // An end of the address by its name, and not by its short id first.
    await expect(form.chosen(form.source)).toHaveText(source.name)
    await expect(form.loadingSources).toHaveCount(0)
    await expect(form.loadingDestinations).toBeVisible()

    letDestinationsGo()

    await expect(form.chosen(form.destination)).toHaveText(destination.name)
    await expect(form.loadingDestinations).toHaveCount(0)
  })

  test("sends every rule as it was typed, and Postfly keeps it so", async ({ page }) => {
    const { source, destination } = await endsFor(page)
    const name = unique("Rules")
    await page.goto(`/connections/new?source=${source.id}&destination=${destination.id}`)
    const form = connectionPages(page)
    const sent = bodiesTo(page, "/api/connections", "POST")
    await form.name.fill(name)

    // A text in the body.
    await form.addRule.click()
    await form.where(1).fill("$.type")
    await form.value(1).fill("invoice.paid")
    // A number in the body.
    await form.addRule.click()
    await form.where(2).fill("$.amount")
    await form.choose(form.condition(2), "is at least")
    await form.value(2).fill("1000")
    // One of the values of a header.
    await form.addRule.click()
    await form.choose(form.target(3), "Header")
    await form.where(3).fill("X-GitHub-Event")
    await form.choose(form.condition(3), "is one of")
    await form.values(3).fill("push")
    await form.values(3).press("Enter")
    await form.values(3).pressSequentially("release")
    // A value that is there.
    await form.addRule.click()
    await form.where(4).fill("$.customer.id")
    await form.choose(form.condition(4), "is there")
    // A header that is not there.
    await form.addRule.click()
    await form.choose(form.target(5), "Header")
    await form.where(5).fill("X-Test")
    await form.choose(form.condition(5), "is not there")
    // A value of JSON that is no text and no number.
    await form.addRule.click()
    await form.where(6).fill("$.note")
    await form.choose(form.condition(6), "does not equal")
    await form.choose(form.kind(6), "null")
    // A number that is compared as a number, and not as a text.
    await form.addRule.click()
    await form.where(7).fill("$.code")
    await form.choose(form.kind(7), "Number")
    await form.value(7).fill("1e3")
    await form.create.click()

    const rules: Rule[] = [
      { path: "$.type", op: "eq", value: "invoice.paid" },
      { path: "$.amount", op: "gte", value: 1000 },
      { header: "X-GitHub-Event", op: "in", value: ["push", "release"] },
      { path: "$.customer.id", op: "exists" },
      { header: "X-Test", op: "exists", value: false },
      { path: "$.note", op: "neq", value: null },
      { path: "$.code", op: "eq", value: 1000 },
    ]
    await expect(shell(page).heading).toHaveText(name)
    expect(sent()[0]?.filterRules).toEqual(rules)
    expect((await connectionOf(page.request, idInAddress(page))).filterRules).toEqual(rules)
    // The page shows the rules as they were typed.
    await expect(form.rulesOf).toHaveCount(7)
    await expect(form.values(3)).toHaveValue("push\nrelease")
    await expect(form.chosen(form.condition(5))).toHaveText("is not there")
    await expect(form.chosen(form.kind(6))).toHaveText("null")
    await expect(form.value(7)).toHaveValue("1000")
  })

  test("offers the types of value that a rule can have, and a field only for a value", async ({
    page,
  }) => {
    await page.goto("/connections/new")
    const form = connectionPages(page)
    await form.addRule.click()

    // A value in the body can be any value of JSON but a list and an object.
    await expect(form.chosen(form.kind(1))).toHaveText("Text")
    await form.kind(1).click()
    await expect(page.getByRole("option")).toHaveText(["Text", "Number", "true", "false", "null"])
    await page.keyboard.press("Escape")
    await expect(page.getByRole("listbox")).toHaveCount(0)
    await form.choose(form.kind(1), "true")
    await expect(form.value(1)).toHaveCount(0)

    // A header is text.
    await form.choose(form.target(1), "Header")
    await expect(form.kind(1)).toHaveCount(0)
    await expect(form.value(1)).toBeVisible()
    await expect(form.where(1)).toHaveAttribute("placeholder", "X-GitHub-Event")

    // A comparison takes a number, and whether there is a value takes none.
    await form.choose(form.condition(1), "is more than")
    await expect(form.kind(1)).toHaveCount(0)
    await expect(form.value(1)).toBeVisible()
    await form.choose(form.condition(1), "is there")
    await expect(form.value(1)).toHaveCount(0)
    await expect(form.values(1)).toHaveCount(0)
  })

  test("takes rules away one by one, and keeps what was typed into the others", async ({
    page,
  }) => {
    const { source, destination } = await endsFor(page)
    await page.goto(`/connections/new?source=${source.id}&destination=${destination.id}`)
    const form = connectionPages(page)
    const sent = bodiesTo(page, "/api/connections", "POST")

    for (const n of [1, 2, 3]) {
      await form.addRule.click()
      await form.where(n).fill(`$.rule${n}`)
    }
    await form.removeRule(2).click()

    await expect(form.rulesOf).toHaveCount(2)
    await expect(form.where(1)).toHaveValue("$.rule1")
    await expect(form.where(2)).toHaveValue("$.rule3")
    // A rule that is added then is a rule of its own.
    await form.addRule.click()
    await form.where(3).fill("$.rule4")
    await expect(form.where(2)).toHaveValue("$.rule3")
    await form.create.click()

    await expect(page).toHaveURL(/\/connections\/view\?id=/)
    expect(sent()[0]?.filterRules).toEqual([
      { path: "$.rule1", op: "eq", value: "" },
      { path: "$.rule3", op: "eq", value: "" },
      { path: "$.rule4", op: "eq", value: "" },
    ])
  })

  test("says when a value that is to be a number is none, and sends nothing until it is", async ({
    page,
  }) => {
    const { source, destination } = await endsFor(page)
    await page.goto(`/connections/new?source=${source.id}&destination=${destination.id}`)
    const form = connectionPages(page)
    const sent = bodiesTo(page, "/api/connections", "POST")
    await form.maxAttempts.fill("0")
    await refusalOf(page, "POST", () => form.create.click())
    await expect(form.retries.getByRole("alert")).toBeVisible()
    await form.addRule.click()
    await form.where(1).fill("$.amount")
    await form.choose(form.kind(1), "Number")
    await form.value(1).fill("1,000")

    await form.create.click()

    // Only what the form says: what the API said is about a request before this one.
    await expect(form.rules.getByRole("alert")).toHaveText('Rule 1: "1,000" is not a number.')
    await expect(form.refusals).toHaveCount(1)
    expect(sent()).toHaveLength(1)

    await form.value(1).fill("1000")
    await form.maxAttempts.fill("8")
    await form.create.click()

    await expect(page).toHaveURL(/\/connections\/view\?id=/)
    expect(sent()[1]?.filterRules).toEqual([{ path: "$.amount", op: "eq", value: 1000 }])
  })

  test("shows what the API says about the rules, at the rules", async ({ page }) => {
    const { source, destination } = await endsFor(page)
    await page.goto(`/connections/new?source=${source.id}&destination=${destination.id}`)
    const form = connectionPages(page)
    await form.addRule.click()
    await form.where(1).fill("type")
    await form.value(1).fill("invoice.paid")

    const refusal = await refusalOf(page, "POST", () => form.create.click())

    expect(refusal.details.field).toBe("filterRules")
    await expect(form.rules.getByRole("alert")).toHaveText(refusal.message)
    await expect(form.refusals).toHaveCount(1)
    await expect(form.where(1)).toHaveValue("type")
    await expect(page).toHaveURL(/\/connections\/new/)
  })

  test("sends what was typed for the retries, and shows what the API says about it", async ({
    page,
  }) => {
    const { source, destination } = await endsFor(page)
    await page.goto(`/connections/new?source=${source.id}&destination=${destination.id}`)
    const form = connectionPages(page)
    const sent = bodiesTo(page, "/api/connections", "POST")

    await form.maxAttempts.fill("0")
    const refusal = await refusalOf(page, "POST", () => form.create.click())

    expect(refusal.details.field).toBe("retryPolicy")
    await expect(form.retries.getByRole("alert")).toHaveText(refusal.message)
    expect(sent()[0]?.retryPolicy).toEqual({ ...DEFAULT_POLICY, maxAttempts: 0 })

    // Text that is no number goes as it was typed, for the API to say so.
    await form.maxAttempts.fill("2.5")
    await form.jitter.fill("a little")
    const again = await refusalOf(page, "POST", () => form.create.click())

    await expect(form.retries.getByRole("alert")).toHaveText(again.message)
    expect(sent()[1]?.retryPolicy).toEqual({
      ...DEFAULT_POLICY,
      maxAttempts: "2.5",
      jitter: "a little",
    })

    await form.maxAttempts.fill("3")
    await form.jitter.fill("0.5")
    await form.schedule.fill("5s 1m,  15m")
    await form.retryOn4xx.click()
    await form.create.click()

    await expect(page).toHaveURL(/\/connections\/view\?id=/)
    const policy = { maxAttempts: 3, schedule: ["5s", "1m", "15m"], jitter: 0.5, retryOn4xx: true }
    expect(sent()[2]?.retryPolicy).toEqual(policy)
    expect((await connectionOf(page.request, idInAddress(page))).retryPolicy).toEqual(policy)
  })

  test("leaves a field of the retries that was emptied to Postfly", async ({ page }) => {
    const { source, destination } = await endsFor(page)
    await page.goto(`/connections/new?source=${source.id}&destination=${destination.id}`)
    const form = connectionPages(page)
    const sent = bodiesTo(page, "/api/connections", "POST")

    await form.maxAttempts.fill("")
    await form.schedule.fill("")
    await expect(form.maxAttempts).toHaveAttribute("placeholder", "8")
    await expect(form.schedule).toHaveAttribute("placeholder", "10s, 30s, 2m, 10m, 1h, 6h, 12h")
    await form.create.click()

    await expect(page).toHaveURL(/\/connections\/view\?id=/)
    expect(sent()[0]?.retryPolicy).toEqual({ jitter: 0.2, retryOn4xx: false })
    expect((await connectionOf(page.request, idInAddress(page))).retryPolicy).toEqual(
      DEFAULT_POLICY
    )
  })

  test("is sent without a source, and shows what the API says at the source", async ({ page }) => {
    const { destination } = await endsFor(page)
    await page.goto(`/connections/new?destination=${destination.id}`)
    const form = connectionPages(page)

    const refusal = await refusalOf(page, "POST", () => form.create.click())

    expect(refusal.details.field).toBe("sourceId")
    await expect(form.field("Source").getByRole("alert")).toHaveText(refusal.message)
    await expect(form.source).toHaveAttribute("aria-invalid", "true")
    await expect(form.refusals).toHaveCount(1)
  })

  test("shows an end of its address that the API does not have, and what the API says", async ({
    page,
  }) => {
    const { destination } = await endsFor(page)
    const nobody = randomUUID()
    await page.goto(`/connections/new?source=${nobody}&destination=${destination.id}`)
    const form = connectionPages(page)

    await expect(form.chosen(form.source)).toHaveText(shortId(nobody))
    const refusal = await refusalOf(page, "POST", () => form.create.click())

    expect(refusal.details.field).toBe("sourceId")
    await expect(form.field("Source").getByRole("alert")).toHaveText(
      "There is no source with this id."
    )
  })

  test("says when there is no source or no destination yet, with the way to one", async ({
    page,
  }) => {
    await page.route("**/api/sources", (route) => route.fulfill({ json: { items: [] } }))
    await page.route("**/api/destinations", (route) => route.fulfill({ json: { items: [] } }))
    await page.goto("/connections/new")
    const form = connectionPages(page)

    await expect(form.field("Source")).toContainText("There is no source yet. Create one first.")
    await expect(form.field("Destination")).toContainText(
      "There is no destination yet. Create one first."
    )

    await form.field("Destination").getByRole("link", { name: "Create one" }).click()

    await expect(page).toHaveURL(/\/destinations\/new$/)
  })

  test("says when the sources could not be loaded", async ({ page }) => {
    await page.route("**/api/sources", (route) => route.abort())
    await page.goto("/connections/new")
    const form = connectionPages(page)

    await expect(form.field("Source").getByRole("alert")).toContainText(UNREACHABLE, {
      timeout: 15_000,
    })
    // The bar goes, also for what did not come, and does not come back.
    await expect(form.loadingSources).toHaveCount(0)
    await expect(form.source).toBeVisible()
  })

  test("shows below the fields what the API says about no field of the screen", async ({
    page,
  }) => {
    const { source, destination } = await endsFor(page)
    await refuse(page, "**/api/connections", "POST", "Something is wrong with it.", "other")
    await page.goto(`/connections/new?source=${source.id}&destination=${destination.id}`)
    const form = connectionPages(page)

    await form.create.click()

    await expect(form.refusals).toHaveText(["Something is wrong with it."])
    await expect(
      page.getByRole("main").locator('[data-slot="field"]').getByRole("alert")
    ).toHaveCount(0)
  })

  test("says when Postfly could not be reached, and creates it at the next try", async ({
    page,
  }) => {
    const { source, destination } = await endsFor(page)
    await page.route("**/api/connections", (route) =>
      route.request().method() === "POST" ? route.abort() : route.continue()
    )
    await page.goto(`/connections/new?source=${source.id}&destination=${destination.id}`)
    const form = connectionPages(page)
    await form.name.fill("Late")

    await form.create.click()

    await expect(form.refusals).toContainText(UNREACHABLE)
    await expect(form.name).toHaveValue("Late")

    await page.unroute("**/api/connections")
    await form.create.click()

    await expect(shell(page).heading).toHaveText("Late")
    await expect(form.refusals).toHaveCount(0)
  })

  test("keeps its button off while the answer is on its way", async ({ page }) => {
    const { source, destination } = await endsFor(page)
    await page.goto(`/connections/new?source=${source.id}&destination=${destination.id}`)
    const form = connectionPages(page)
    const sent = bodiesTo(page, "/api/connections", "POST")
    const letGo = await holdBackOf(page, "**/api/connections", "POST")

    await form.name.fill("Slow")
    await form.create.click()

    await expect(form.create).toBeDisabled()
    await form.name.press("Enter")
    expect(sent()).toHaveLength(1)

    letGo()

    await expect(shell(page).heading).toHaveText("Slow")
    expect(sent()).toHaveLength(1)
  })

  test("is sent with the key that sends a form", async ({ page }) => {
    const { source, destination } = await endsFor(page)
    const name = unique("Typed")
    await page.goto(`/connections/new?source=${source.id}&destination=${destination.id}`)
    const form = connectionPages(page)

    await form.name.fill(name)
    await form.name.press("Enter")

    await expect(shell(page).heading).toHaveText(name)
  })

  test("starts disabled when it is not enabled", async ({ page }) => {
    const { source, destination } = await endsFor(page)
    await page.goto(`/connections/new?source=${source.id}&destination=${destination.id}`)
    const form = connectionPages(page)
    const sent = bodiesTo(page, "/api/connections", "POST")

    await form.enabled.click()
    await form.create.click()

    await expect(form.badge).toHaveText("Disabled")
    expect(sent()[0]?.enabled).toBe(false)
    expect((await connectionOf(page.request, idInAddress(page))).enabled).toBe(false)
  })

  test("is left with Cancel, and creates nothing", async ({ page }) => {
    await page.goto("/connections/new")
    const form = connectionPages(page)
    const sent = bodiesTo(page, "/api/connections", "POST")
    await form.name.fill("Never")

    await form.cancel.click()

    await expect(page).toHaveURL(/\/connections$/)
    expect(sent()).toEqual([])
  })

  test("says where to read about the rules and the retries", async ({ page }) => {
    await page.goto("/connections/new")
    const form = connectionPages(page)
    const filters = form.rules.getByRole("link", { name: "how a rule compares" })
    const retries = form.retries.getByRole("link", { name: "the retry policy" })

    await expect(filters).toHaveAttribute("href", /\/docs\/filters\.md#operators$/)
    await expect(filters).toHaveAttribute("target", "_blank")
    await expect(retries).toHaveAttribute("href", /\/docs\/retries\.md#the-retry-policy$/)
    await expect(retries).toHaveAttribute("rel", "noreferrer")
  })

  test("fits a phone, with rules", async ({ page }) => {
    await page.setViewportSize({ width: 390, height: 844 })
    await page.goto("/connections/new")
    const form = connectionPages(page)

    await form.addRule.click()
    await form.addRule.click()
    await form.choose(form.condition(2), "is one of")
    await form.values(2).fill(`a value that is long ${"x".repeat(80)}`)

    await expect(form.values(2)).toBeVisible()
    expect(await scrollsSideways(page)).toBe(false)
  })
})

test.describe("the page of a connection", () => {
  test.beforeEach(async ({ page }) => {
    await signIn(page)
  })

  test("says what the connection is, and where it goes", async ({ page }) => {
    await page.goto(pathOf(stage.named.id))
    const connection = connectionPages(page)

    await expect(shell(page).heading).toHaveText(stage.named.name)
    await expect(connection.badge).toHaveText("Enabled")
    await expect(connection.status).toContainText(
      `From ${stage.shop.name} to ${stage.billing.name}`
    )
    await expect(connection.warning).toHaveCount(0)
    await expect(shell(page).breadcrumbs.getByRole("listitem")).toHaveText([
      "Connections",
      stage.named.name,
    ])
    await expect(page).toHaveTitle("Connection · Postfly")
    await expect(shell(page).current).toHaveText("Connections")

    await connection.status.getByRole("link", { name: stage.billing.name }).click()

    await expect(page).toHaveURL(`/destinations/view?id=${stage.billing.id}`)

    await page.goBack()
    await connection.status.getByRole("link", { name: stage.shop.name }).click()

    await expect(page).toHaveURL(`/sources/view?id=${stage.shop.id}`)
  })

  test("calls a connection without a name by its ends, and says that it is disabled", async ({
    page,
  }) => {
    await page.goto(pathOf(stage.unnamed.id))
    const connection = connectionPages(page)
    const title = endsOf(stage.shop, stage.archive)

    await expect(shell(page).heading).toHaveText(title)
    await expect(shell(page).breadcrumbs.getByRole("listitem")).toHaveText(["Connections", title])
    await expect(connection.badge).toHaveText("Disabled")
    await expect(connection.warning).toHaveText(
      "The connection is disabled: the events of its source do not go to its destination" +
        " through it. An event that arrives meanwhile gets no delivery from it. A replay sends" +
        " it, once the connection is enabled again."
    )
    expect(await contrastOf(connection.badge)).toBeGreaterThanOrEqual(4.5)
    expect(await contrastOf(connection.warning)).toBeGreaterThanOrEqual(4.5)
  })

  test("asks for the connection and its ends once, for the page and the breadcrumbs", async ({
    page,
  }) => {
    const asked = requestsTo(page, `/api/connections/${stage.unnamed.id}`)
    const source = requestsTo(page, `/api/sources/${stage.shop.id}`)
    const destination = requestsTo(page, `/api/destinations/${stage.archive.id}`)
    await page.goto(pathOf(stage.unnamed.id))

    await expect(shell(page).breadcrumbs.getByRole("listitem")).toHaveText([
      "Connections",
      endsOf(stage.shop, stage.archive),
    ])
    await expect(shell(page).heading).toHaveText(endsOf(stage.shop, stage.archive))
    expect(asked).toHaveLength(1)
    expect(source).toHaveLength(1)
    expect(destination).toHaveLength(1)
  })

  test("calls an end by its short id until its name is there", async ({ page }) => {
    const letGo = await holdBack(page, `**/api/sources/${stage.shop.id}`)
    await page.goto(pathOf(stage.unnamed.id))

    await expect(shell(page).heading).toHaveText(
      `${shortId(stage.shop.id)} → ${stage.archive.name}`
    )

    letGo()

    await expect(shell(page).heading).toHaveText(endsOf(stage.shop, stage.archive))
  })

  test("has gray bars until the connection is there", async ({ page }) => {
    const letGo = await holdBack(page, `**/api/connections/${stage.named.id}`)
    await page.goto(pathOf(stage.named.id))
    const connection = connectionPages(page)

    await expect(connection.loading).toBeVisible()
    await expect(connection.save).toHaveCount(0)
    await expect(shell(page).breadcrumbs.getByRole("listitem")).toHaveText([
      "Connections",
      shortId(stage.named.id),
    ])

    letGo()

    await expect(shell(page).heading).toHaveText(stage.named.name)
    await expect(connection.loading).toHaveCount(0)
  })

  test("says when the connection could not be loaded, and tries again", async ({ page }) => {
    await page.route(`**/api/connections/${stage.named.id}`, (route) => route.abort())
    await page.goto(pathOf(stage.named.id))
    const connection = connectionPages(page)

    await expect(connection.problem).toContainText(UNREACHABLE, { timeout: 15_000 })

    await page.unroute(`**/api/connections/${stage.named.id}`)
    await connection.problem.getByRole("button", { name: "Try again" }).click()

    await expect(shell(page).heading).toHaveText(stage.named.name)
    await expect(connection.problem).toHaveCount(0)
  })

  test("says that there is no such connection, in the words of the API, and asks once", async ({
    page,
  }) => {
    await page.clock.install()
    const nobody = randomUUID()
    const asked = requestsTo(page, `/api/connections/${nobody}`)
    await page.goto(pathOf(nobody))
    const connection = connectionPages(page)

    await expect(connection.problem).toContainText("There is no connection with this id.")
    await expect(connection.problem.getByRole("button", { name: "Try again" })).toHaveCount(0)
    await page.clock.fastForward(30_000)
    await comeBack(page)
    await page.clock.fastForward(30_000)
    expect(asked).toHaveLength(1)

    await connection.problem.getByRole("link", { name: "Back to the connections" }).click()

    await expect(page).toHaveURL(/\/connections$/)
  })

  test("shows what the API says about an id that is none", async ({ page }) => {
    const answer = await page.request.get("/api/connections/not-an-id")
    const { error } = (await answer.json()) as { error: { message: string } }
    await page.goto("/connections/view?id=not-an-id")
    const connection = connectionPages(page)

    await expect(connection.problem).toContainText(error.message)
    await expect(shell(page).breadcrumbs.getByRole("listitem")).toHaveText([
      "Connections",
      "not-an-id",
    ])
  })

  test("says that an address without an id names no connection, and asks nothing", async ({
    page,
  }) => {
    const asked: string[] = []
    page.on("request", (request) => {
      if (new URL(request.url()).pathname.startsWith("/api/connections")) {
        asked.push(request.url())
      }
    })
    await page.goto("/connections/view")
    const connection = connectionPages(page)

    await expect(connection.problem).toContainText("This address names no connection.")
    await expect(shell(page).breadcrumbs.getByRole("listitem")).toHaveText([
      "Connections",
      "Connection",
    ])

    await page.goto("/connections/view?id=")

    await expect(connection.problem).toContainText("This address names no connection.")
    expect(asked).toEqual([])
  })

  test("says that its connection is gone when somebody else deleted it", async ({ page }) => {
    const gone = await connectionFor(page)
    await page.goto(pathOf(gone.id))
    const connection = connectionPages(page)
    await expect(shell(page).heading).toHaveText(gone.name)

    await send(page.request, "DELETE", `/api/connections/${gone.id}`)
    await comeBack(page)

    await expect(connection.problem).toContainText("There is no connection with this id.")
    await expect(connection.save).toHaveCount(0)
    await expect(connection.remove).toHaveCount(0)
    await expect(shell(page).breadcrumbs.getByRole("listitem")).toHaveText([
      "Connections",
      shortId(gone.id),
    ])
  })

  test("fits a phone, with rules and a name that is long", async ({ page }) => {
    await page.setViewportSize({ width: 390, height: 844 })
    await page.goto(pathOf(stage.rich.id))
    const connection = connectionPages(page)

    await expect(connection.remove).toBeVisible()
    await expect(connection.rulesOf).toHaveCount(5)
    expect(await scrollsSideways(page)).toBe(false)
  })
})

test.describe("the settings of a connection", () => {
  test.beforeEach(async ({ page }) => {
    await signIn(page)
  })

  test("show the connection as it is, a rule that the form cannot show as it came", async ({
    page,
  }) => {
    await page.goto(pathOf(stage.rich.id))
    const form = connectionPages(page)

    await expect(form.name).toHaveValue(stage.rich.name)
    // Its ends are not to be changed.
    await expect(form.source).toHaveCount(0)
    await expect(form.destination).toHaveCount(0)
    await expect(form.rulesOf).toHaveCount(5)
    await expect(form.where(1)).toHaveValue("$.type")
    await expect(form.chosen(form.condition(1))).toHaveText("equals")
    await expect(form.value(1)).toHaveValue("invoice.paid")
    await expect(form.chosen(form.condition(2))).toHaveText("is at least")
    await expect(form.value(2)).toHaveValue("1000")
    await expect(form.chosen(form.target(3))).toHaveText("Header")
    await expect(form.values(3)).toHaveValue("push\nrelease")
    await expect(form.chosen(form.condition(4))).toHaveText("is there")
    await expect(form.rule(5)).toContainText(
      "The form cannot show this rule. It stays as it is, unless it is removed."
    )
    // As the API gives it: PostgreSQL orders the names its own way.
    const kept = (await connectionOf(page.request, stage.rich.id)).filterRules[4]
    expect(kept).toEqual(KEPT)
    await expect(form.rule(5)).toContainText(JSON.stringify(kept))
    await expect(form.maxAttempts).toHaveValue("3")
    await expect(form.schedule).toHaveValue("5s, 1m")
    await expect(form.jitter).toHaveValue("0")
    await expect(form.retryOn4xx).toBeChecked()
    await expect(form.enabled).toBeChecked()
    await expect(form.save).toBeDisabled()
    await expect(form.discard).toHaveCount(0)
  })

  test("send the field that was changed, and no other", async ({ page }) => {
    const connection = await connectionFor(page, {
      filterRules: [KEPT, { path: "$.amount", op: "gte", value: 1e3 }],
    })
    const name = unique("Renamed")
    await page.goto(pathOf(connection.id))
    const form = connectionPages(page)
    const sent = bodiesTo(page, `/api/connections/${connection.id}`, "PATCH")
    await expect(form.name).toHaveValue(connection.name)

    await form.name.fill(name)
    await form.save.click()

    await expect(form.toast).toContainText("The changes are saved.")
    await expect(shell(page).heading).toHaveText(name)
    expect(sent()).toEqual([{ name }])
    await expect(form.save).toBeDisabled()
  })

  test("take the name away, and call the connection by its ends then", async ({ page }) => {
    const connection = await connectionFor(page)
    await page.goto(pathOf(connection.id))
    const form = connectionPages(page)
    const sent = bodiesTo(page, `/api/connections/${connection.id}`, "PATCH")
    await expect(form.name).toHaveValue(connection.name)

    await form.name.fill("")
    await form.save.click()

    const title = endsOf(connection.source, connection.destination)
    await expect(shell(page).heading).toHaveText(title)
    await expect(shell(page).breadcrumbs.getByRole("listitem")).toHaveText(["Connections", title])
    expect(sent()).toEqual([{ name: null }])
  })

  test("send all rules when one changed, a rule that the form cannot show as it came", async ({
    page,
  }) => {
    const connection = await connectionFor(page, {
      filterRules: [{ path: "$.type", op: "eq", value: "invoice.paid" }, KEPT],
    })
    await page.goto(pathOf(connection.id))
    const form = connectionPages(page)
    const sent = bodiesTo(page, `/api/connections/${connection.id}`, "PATCH")

    await form.value(1).fill("invoice.failed")
    await form.addRule.click()
    await form.choose(form.target(3), "Header")
    await form.where(3).fill("X-Shop")
    await form.value(3).fill("north")
    await form.save.click()

    const rules = [
      { path: "$.type", op: "eq", value: "invoice.failed" },
      KEPT,
      { header: "X-Shop", op: "eq", value: "north" },
    ]
    await expect(form.toast).toContainText("The changes are saved.")
    expect(sent()).toEqual([{ filterRules: rules }])
    expect((await connectionOf(page.request, connection.id)).filterRules).toEqual(rules)
  })

  test("take every rule away, so that every event goes", async ({ page }) => {
    const connection = await connectionFor(page, { filterRules: [KEPT] })
    await page.goto(pathOf(connection.id))
    const form = connectionPages(page)
    const sent = bodiesTo(page, `/api/connections/${connection.id}`, "PATCH")

    await form.removeRule(1).click()
    await expect(form.rules).toContainText("No rules: every event goes.")
    await form.save.click()

    await expect(form.toast).toContainText("The changes are saved.")
    expect(sent()).toEqual([{ filterRules: [] }])
    expect((await connectionOf(page.request, connection.id)).filterRules).toEqual([])
  })

  test("send the whole retry policy when a part of it changed", async ({ page }) => {
    const connection = await connectionFor(page)
    await page.goto(pathOf(connection.id))
    const form = connectionPages(page)
    const sent = bodiesTo(page, `/api/connections/${connection.id}`, "PATCH")

    await form.jitter.fill("0.5")
    await form.save.click()

    await expect(form.toast).toContainText("The changes are saved.")
    expect(sent()).toEqual([{ retryPolicy: { ...DEFAULT_POLICY, jitter: 0.5 } }])
    await expect(form.jitter).toHaveValue("0.5")
  })

  test("disable a connection, and say so", async ({ page }) => {
    const connection = await connectionFor(page)
    await page.goto(pathOf(connection.id))
    const form = connectionPages(page)
    const sent = bodiesTo(page, `/api/connections/${connection.id}`, "PATCH")

    await form.enabled.click()
    await form.save.click()

    await expect(form.badge).toHaveText("Disabled")
    await expect(form.warning).toBeVisible()
    expect(sent()).toEqual([{ enabled: false }])
  })

  test("have nothing to save when what was typed is what the connection has", async ({ page }) => {
    await page.goto(pathOf(stage.rich.id))
    const form = connectionPages(page)
    await expect(form.name).toHaveValue(stage.rich.name)

    await form.value(1).fill("invoice.failed")
    await expect(form.save).toBeEnabled()
    await form.value(1).fill("invoice.paid")
    // Waits that are written another way are the same waits.
    await form.schedule.fill("5s 1m")

    await expect(form.save).toBeDisabled()
    await expect(form.discard).toBeVisible()
  })

  test("take back what was typed, and send nothing", async ({ page }) => {
    await page.goto(pathOf(stage.rich.id))
    const form = connectionPages(page)
    const sent = bodiesTo(page, `/api/connections/${stage.rich.id}`, "PATCH")
    await expect(form.name).toHaveValue(stage.rich.name)

    await form.name.fill("Something else")
    await form.removeRule(5).click()
    await form.removeRule(1).click()
    await form.addRule.click()
    await form.maxAttempts.fill("9")
    await form.enabled.click()
    await form.discard.click()

    await expect(form.name).toHaveValue(stage.rich.name)
    await expect(form.rulesOf).toHaveCount(5)
    await expect(form.value(1)).toHaveValue("invoice.paid")
    await expect(form.maxAttempts).toHaveValue("3")
    await expect(form.enabled).toBeChecked()
    await expect(form.save).toBeDisabled()
    await expect(form.discard).toHaveCount(0)
    expect(sent()).toEqual([])
  })

  test("show what the API says at the field that it names, and keep what was typed", async ({
    page,
  }) => {
    const connection = await connectionFor(page)
    await page.goto(pathOf(connection.id))
    const form = connectionPages(page)
    await expect(form.name).toHaveValue(connection.name)

    await form.name.fill("x".repeat(101))
    const refusal = await refusalOf(page, "PATCH", () => form.save.click())

    expect(refusal.details.field).toBe("name")
    await expect(form.field("Name").getByRole("alert")).toHaveText(refusal.message)
    await expect(form.name).toHaveAttribute("aria-invalid", "true")
    await expect(form.refusals).toHaveCount(1)
    await expect(form.toast).toHaveCount(0)

    await form.discard.click()

    await expect(form.refusals).toHaveCount(0)
    await expect(form.name).toHaveValue(connection.name)
  })

  test("show below the fields what the API says about no field of the screen", async ({ page }) => {
    const connection = await connectionFor(page)
    await page.goto(pathOf(connection.id))
    const form = connectionPages(page)
    await expect(form.name).toHaveValue(connection.name)
    // A connection keeps its source: the settings have no field for it.
    await refuse(
      page,
      `**/api/connections/${connection.id}`,
      "PATCH",
      "A connection keeps its source.",
      "sourceId"
    )

    await form.name.fill("Something else")
    await form.save.click()

    await expect(form.refusals).toHaveText(["A connection keeps its source."])
    await expect(
      page.getByRole("main").locator('[data-slot="field"]').getByRole("alert")
    ).toHaveCount(0)
  })

  test("say when a value that is to be a number is none, and send nothing", async ({ page }) => {
    const connection = await connectionFor(page)
    await page.goto(pathOf(connection.id))
    const form = connectionPages(page)
    const sent = bodiesTo(page, `/api/connections/${connection.id}`, "PATCH")
    await form.addRule.click()
    await form.where(1).fill("$.code")
    await form.choose(form.condition(1), "is one of")
    await form.choose(form.kind(1), "Number")
    await form.values(1).fill("200\nok")

    await form.save.click()

    await expect(form.rules.getByRole("alert")).toHaveText('Rule 1: "ok" is not a number.')
    expect(sent()).toEqual([])
  })

  test("say when Postfly could not be reached, and save at the next try", async ({ page }) => {
    const connection = await connectionFor(page)
    const name = unique("Late")
    await page.goto(pathOf(connection.id))
    const form = connectionPages(page)
    await expect(form.name).toHaveValue(connection.name)
    await page.route(`**/api/connections/${connection.id}`, (route) =>
      route.request().method() === "PATCH" ? route.abort() : route.continue()
    )

    await form.name.fill(name)
    await form.save.click()

    await expect(form.refusals).toContainText(UNREACHABLE)
    await expect(form.name).toHaveValue(name)

    await page.unroute(`**/api/connections/${connection.id}`)
    await form.save.click()

    await expect(shell(page).heading).toHaveText(name)
    await expect(form.refusals).toHaveCount(0)
  })

  test("leave what somebody else changed meanwhile", async ({ page }) => {
    const connection = await connectionFor(page)
    const theirs = unique("Theirs")
    await page.goto(pathOf(connection.id))
    const form = connectionPages(page)
    const sent = bodiesTo(page, `/api/connections/${connection.id}`, "PATCH")
    await expect(form.name).toHaveValue(connection.name)

    await form.maxAttempts.fill("4")
    await send(page.request, "PATCH", `/api/connections/${connection.id}`, { name: theirs })
    await comeBack(page)
    await expect(shell(page).heading).toHaveText(theirs)
    await expect(form.name).toHaveValue(connection.name)
    await form.save.click()

    await expect(form.toast).toContainText("The changes are saved.")
    expect(sent()).toEqual([{ retryPolicy: { ...DEFAULT_POLICY, maxAttempts: 4 } }])
    expect(await connectionOf(page.request, connection.id)).toMatchObject({
      name: theirs,
      retryPolicy: { maxAttempts: 4 },
    })
    await expect(form.name).toHaveValue(theirs)
  })

  test("keep their button off while the answer is on its way", async ({ page }) => {
    const connection = await connectionFor(page)
    const name = unique("Slow")
    await page.goto(pathOf(connection.id))
    const form = connectionPages(page)
    const sent = bodiesTo(page, `/api/connections/${connection.id}`, "PATCH")
    await expect(form.name).toHaveValue(connection.name)
    const letGo = await holdBackOf(page, `**/api/connections/${connection.id}`, "PATCH")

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
    const connection = await connectionFor(page)
    const name = unique("Typed")
    await page.goto(pathOf(connection.id))
    const form = connectionPages(page)
    await expect(form.name).toHaveValue(connection.name)

    await form.name.fill(name)
    await form.name.press("Enter")

    await expect(shell(page).heading).toHaveText(name)
  })

  test("are those of the connection of the address, and nothing of another one", async ({
    page,
  }) => {
    const goTo = (id: string) =>
      page.evaluate((path) => window.history.pushState(null, "", path), pathOf(id))
    await page.goto(pathOf(stage.named.id))
    const form = connectionPages(page)
    await expect(form.name).toHaveValue(stage.named.name)
    await goTo(stage.rich.id)
    await expect(form.name).toHaveValue(stage.rich.name)
    const sent = bodiesTo(page, `/api/connections/${stage.named.id}`, "PATCH")

    await form.name.fill("Typed for another connection")
    await form.removeRule(1).click()
    await goTo(stage.named.id)

    await expect(shell(page).heading).toHaveText(stage.named.name)
    await expect(form.name).toHaveValue(stage.named.name)
    await expect(form.rulesOf).toHaveCount(1)
    await expect(form.save).toBeDisabled()
    expect(sent()).toEqual([])
  })

  test("route the events that arrive from then on by the rules that were saved", async ({
    page,
  }) => {
    const hook = await startDestination()
    try {
      const source = await createSource(page.request)
      const destination = await createDestination(page.request, hook.url("/ok"))
      const connection = await createConnection(page.request, source, destination)
      const before = await sendWebhook(page.request, source, "{}", { "X-Kind": "other" })
      await page.goto(pathOf(connection.id))
      const form = connectionPages(page)

      await form.addRule.click()
      await form.choose(form.target(1), "Header")
      await form.where(1).fill("X-Kind")
      await form.value(1).fill("wanted")
      await form.save.click()
      await expect(form.toast).toContainText("The changes are saved.")

      const wanted = await sendWebhook(page.request, source, "{}", { "X-Kind": "wanted" })
      const other = await sendWebhook(page.request, source, "{}", { "X-Kind": "other" })
      await expect
        .poll(() => deliveryStates(page.request, wanted), { timeout: 20_000 })
        .toEqual(["SUCCEEDED"])
      expect(await deliveryStates(page.request, other)).toEqual(["FILTERED"])
      // An event that came before the change went as the connection was then.
      await expect
        .poll(() => deliveryStates(page.request, before), { timeout: 20_000 })
        .toEqual(["SUCCEEDED"])
    } finally {
      await hook.close()
    }
  })
})

test.describe("deleting a connection", () => {
  test.beforeEach(async ({ page }) => {
    await signIn(page)
  })

  const deletions = (page: Page, id: string) => {
    const sent = requestsTo(page, `/api/connections/${id}`)
    return () => sent.filter((request) => request.method === "DELETE").length
  }

  test("is asked for first, and not done when the question is called off", async ({ page }) => {
    const connection = await connectionFor(page)
    await page.goto(pathOf(connection.id))
    const view = connectionPages(page)
    const deleted = deletions(page, connection.id)

    await expect(page.getByRole("main")).toContainText(
      "The source, the destination and the events stay. The deliveries of the connection go" +
        " with it."
    )
    await view.remove.click()

    await expect(view.deleteDialog).toContainText(`Delete ${connection.name}?`)
    await expect(view.deleteDialog).toContainText("nothing brings the deliveries back.")

    await view.deleteDialog.getByRole("button", { name: "Cancel" }).click()

    await expect(view.deleteDialog).toHaveCount(0)
    expect(deleted()).toBe(0)
    expect((await connectionOf(page.request, connection.id)).name).toBe(connection.name)
  })

  test("is not done by a click next to the question, or by the key that closes it", async ({
    page,
  }) => {
    const connection = await connectionFor(page)
    await page.goto(pathOf(connection.id))
    const view = connectionPages(page)
    const deleted = deletions(page, connection.id)

    await view.remove.click()
    await expect(view.deleteDialog).toBeVisible()
    await page.mouse.click(5, 5)

    await expect(view.deleteDialog).toBeVisible()

    await page.keyboard.press("Escape")

    await expect(view.deleteDialog).toHaveCount(0)
    expect(deleted()).toBe(0)
  })

  test("takes the connection and its deliveries away, and leads to the list", async ({ page }) => {
    const hook = await startDestination()
    try {
      const source = await createSource(page.request)
      const destination = await createDestination(page.request, hook.url("/ok"))
      const name = unique("Delivered")
      const connection = await createConnection(page.request, source, destination, { name })
      const event = await sendWebhook(page.request, source)
      await expect
        .poll(() => deliveryStates(page.request, event), { timeout: 20_000 })
        .toEqual(["SUCCEEDED"])
      await page.goto(pathOf(connection.id))
      const view = connectionPages(page)
      await expect(shell(page).heading).toHaveText(name)
      const asked = requestsTo(page, `/api/connections/${connection.id}`)

      await view.remove.click()
      await view.confirmDelete.click()

      await expect(page).toHaveURL(/\/connections$/)
      await expect(view.toast).toContainText(`${name} is deleted.`)
      await expect(view.row(stage.named.name)).toBeVisible()
      await expect(view.row(name)).toHaveCount(0)
      expect((await page.request.get(`/api/connections/${connection.id}`)).status()).toBe(404)
      expect((await page.request.get(`/api/events/${event}`)).status()).toBe(200)
      expect(await deliveryStates(page.request, event)).toEqual([])
      expect(asked.map((request) => request.method)).toEqual(["DELETE"])
    } finally {
      await hook.close()
    }
  })

  test("shows what the API says when it refuses", async ({ page }) => {
    const connection = await connectionFor(page)
    await page.goto(pathOf(connection.id))
    const view = connectionPages(page)
    await expect(shell(page).heading).toHaveText(connection.name)
    await refuse(page, `**/api/connections/${connection.id}`, "DELETE", "Not now.")

    await view.remove.click()
    await view.confirmDelete.click()

    await expect(view.deleteDialog.getByRole("alert")).toHaveText("Not now.")
    await expect(view.confirmDelete).toBeEnabled()
    await expect(page).toHaveURL(pathOf(connection.id))

    await view.deleteDialog.getByRole("button", { name: "Cancel" }).click()
    await view.remove.click()

    await expect(view.deleteDialog.getByRole("alert")).toHaveCount(0)
  })

  test("leaves nothing of the connection for the way back to its page", async ({ page }) => {
    const connection = await connectionFor(page)
    await page.goto(pathOf(connection.id))
    const view = connectionPages(page)
    await expect(shell(page).heading).toHaveText(connection.name)
    await view.remove.click()
    await view.confirmDelete.click()
    await expect(page).toHaveURL(/\/connections$/)
    await expect(view.row(stage.named.name)).toBeVisible()
    const letGo = await holdBack(page, `**/api/connections/${connection.id}`)

    await page.goBack()

    await expect(view.loading).toBeVisible()
    await expect(page.getByRole("main")).not.toContainText(connection.name)
    await expect(shell(page).breadcrumbs.getByRole("listitem")).toHaveText([
      "Connections",
      shortId(connection.id),
    ])

    letGo()

    await expect(view.problem).toContainText("There is no connection with this id.")
  })

  test("keeps its button off while the answer is on its way", async ({ page }) => {
    const connection = await connectionFor(page)
    await page.goto(pathOf(connection.id))
    const view = connectionPages(page)
    const deleted = deletions(page, connection.id)
    await expect(shell(page).heading).toHaveText(connection.name)
    const letGo = await holdBackOf(page, `**/api/connections/${connection.id}`, "DELETE")

    await view.remove.click()
    await view.confirmDelete.click()

    await expect(view.confirmDelete).toBeDisabled()
    expect(deleted()).toBe(1)

    letGo()

    await expect(page).toHaveURL(/\/connections$/)
    expect(deleted()).toBe(1)
  })
})

test.describe("a visitor who is sent to the sign-in page from a connection", () => {
  test("is back at the connection after the sign-in", async ({ page }) => {
    await page.goto(pathOf(stage.named.id))
    await expect(page).toHaveURL(/\/login\?next=/)

    const form = authPage(page)
    await form.email.fill(ADMIN.email)
    await form.password.fill(ADMIN.password)
    await form.login.click()

    await expect(page).toHaveURL(pathOf(stage.named.id))
    await expect(shell(page).heading).toHaveText(stage.named.name)
  })

  test("is back at the form of a new connection, with its source, after the sign-in", async ({
    page,
  }) => {
    const path = `/connections/new?source=${stage.shop.id}`
    await page.goto(path)
    await expect(page).toHaveURL(/\/login\?next=/)
    expect(new URL(page.url()).searchParams.get("next")).toBe(path)

    const form = authPage(page)
    await form.email.fill(ADMIN.email)
    await form.password.fill(ADMIN.password)
    await form.login.click()

    await expect(page).toHaveURL(path)
    const connection = connectionPages(page)
    await expect(connection.chosen(connection.source)).toHaveText(stage.shop.name)
  })
})
