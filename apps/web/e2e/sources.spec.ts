import { randomUUID } from "node:crypto"

import { type APIRequestContext, expect, type Page, test } from "@playwright/test"

import { ADMIN, send, signIn } from "./support/admin"
import { authPage, holdBack, requestsTo } from "./support/auth"
import { comeBack, copied, forget, inMemory, scrollsSideways } from "./support/browser"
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
import { shell } from "./support/shell"
import { allSources, idInAddress, run, sourceOf, sourcePages } from "./support/sources"

const GITHUB_SECRET = "e2e-github-secret-4tZq"
const STRIPE_SECRET = "whsec_e2e7Yk2mQ9bN"
const HMAC_SECRET = "e2e-hmac-secret-Lr8w"
const PLACEHOLDER = "SECRET='the secret of this source'"
const EXAMPLE_BODY = '{"hello":"world"}'
const UNREACHABLE = "Postfly could not be reached."

/** What the tests of this file look at and leave as it is. It is made once, through the API. */
interface Stage {
  /** A source that checks nothing. */
  plain: Source
  github: Source
  /** A Stripe source with a tolerance of its own. */
  stripe: Source
  /** An HMAC source with every option set to something that is not what Postfly would take. */
  hmac: Source
  /** A source that checks a signature and has no secret to check it with. */
  unsigned: Source
  /** A source that is not enabled. */
  off: Source
}

let stage: Stage

test.beforeAll(async ({ playwright, baseURL }) => {
  const request = await playwright.request.newContext({ baseURL })
  await send(request, "POST", "/api/auth/login", ADMIN)
  stage = {
    plain: await createSource(request),
    github: await createSource(request, { verifier: "github", secret: GITHUB_SECRET }),
    stripe: await createSource(request, {
      verifier: "stripe",
      verifierConfig: { toleranceSeconds: 600 },
      secret: STRIPE_SECRET,
    }),
    hmac: await createSource(request, {
      verifier: "hmac",
      verifierConfig: {
        header: "X-Shop-Signature",
        algorithm: "sha512",
        encoding: "base64",
        prefix: "v1=",
      },
      secret: HMAC_SECRET,
      dedupeMode: "header",
      dedupeHeader: "X-Shop-Request",
    }),
    unsigned: await createSource(request, { verifier: "github" }),
    off: await createSource(request, { enabled: false }),
  }
  await request.dispose()
})

const pathOf = (id: string) => `/sources/view?id=${id}`

/** An id as the breadcrumbs write it until they know the name of its thing. */
const shortId = (id: string) => `${id.slice(0, 8)}…${id.slice(-4)}`

/** A slug that no other test and no earlier run has used. */
const aSlug = () => `shop-${randomUUID().slice(0, 8)}`

/** The bodies of the requests of a kind that a page sends to a URL from now on. */
function bodiesTo(page: Page, path: string, method: string) {
  const sent = requestsTo(page, path)
  return () =>
    sent
      .filter((request) => request.method === method)
      .map((request) => JSON.parse(request.body ?? "null") as Record<string, unknown>)
}

interface Refusal {
  code: string
  message: string
  details: { field?: string }
}

/** What the API says about the next request of a kind that the page sends for a source. */
async function refusalOf(page: Page, method: string, act: () => Promise<void>): Promise<Refusal> {
  const answered = page.waitForResponse(
    (response) =>
      response.request().method() === method &&
      new URL(response.url()).pathname.startsWith("/api/sources")
  )
  await act()
  const response = await answered
  expect(response.ok(), "the API refuses the request").toBe(false)
  return ((await response.json()) as { error: Refusal }).error
}

/** Answers the requests of a kind to a URL in the place of the API, with a refusal. */
const refuse = (page: Page, url: string, method: string, message: string, field?: string) =>
  page.route(url, (route) =>
    route.request().method() === method
      ? route.fulfill({
          status: 400,
          json: {
            error: { code: "invalid_input", message, details: field ? { field } : {} },
          },
        })
      : route.continue()
  )

/** An event as the API shows it. */
const eventOf = async (request: APIRequestContext, id: string) =>
  (await (await request.get(`/api/events/${id}`)).json()) as { sourceId: string; verified: boolean }

/** How many events a source has. */
const eventsOf = async (request: APIRequestContext, source: Source) =>
  ((await (await request.get(`/api/events?source=${source.id}`)).json()) as { items: unknown[] })
    .items.length

/** The example of a page, with the secret of the source in the place that is meant for it. */
function withSecret(example: string, secret: string) {
  const [first, ...rest] = example.split("\n")
  expect(first).toBe(PLACEHOLDER)
  return [`SECRET='${secret}'`, ...rest].join("\n")
}

/** What Postfly answered to an example that was run. */
const answerOf = (output: string) => JSON.parse(output) as { id?: string; error?: { code: string } }

test.describe("the list of sources", () => {
  test.beforeEach(async ({ page }) => {
    await signIn(page)
  })

  test("has every source of the API, in its order", async ({ page }) => {
    await page.goto("/sources")
    const list = sourcePages(page)

    await expect(list.table.getByRole("columnheader")).toHaveText([
      "Name",
      "URL",
      "Verifier",
      "Status",
    ])
    const names = (await allSources(page.request)).map((source) => source.name)
    await expect(list.names).toHaveText(names)
    await expect(shell(page).heading).toHaveText("Sources")
    await expect(page).toHaveTitle("Sources · Postfly")
    await expect(shell(page).current).toHaveText("Sources")
  })

  test("says of a source where its webhooks go, what checks them and if it takes them", async ({
    page,
    baseURL,
  }) => {
    await page.goto("/sources")
    const { cell } = sourcePages(page)

    await expect(cell(stage.plain.name, 1).locator("code")).toHaveText(
      `${baseURL}/in/${stage.plain.slug}`
    )
    await expect(cell(stage.plain.name, 2)).toHaveText("None")
    await expect(cell(stage.plain.name, 3)).toHaveText("Enabled")
    await expect(cell(stage.github.name, 2)).toHaveText("GitHub")
    await expect(cell(stage.stripe.name, 2)).toHaveText("Stripe")
    await expect(cell(stage.hmac.name, 2)).toHaveText("HMAC")
    await expect(cell(stage.off.name, 3)).toHaveText("Disabled")
  })

  test("marks a source that checks a signature and has no secret", async ({ page }) => {
    await page.goto("/sources")
    const { cell } = sourcePages(page)

    await expect(cell(stage.unsigned.name, 2)).toHaveText("GitHubNo secret")
    await expect(cell(stage.unsigned.name, 2).locator('[data-slot="badge"]')).toHaveText(
      "No secret"
    )
    // Not a source that checks nothing, and not one that has its secret.
    await expect(cell(stage.plain.name, 2).locator('[data-slot="badge"]')).toHaveCount(0)
    await expect(cell(stage.github.name, 2).locator('[data-slot="badge"]')).toHaveCount(0)
  })

  test("leads to the page of a source by its name", async ({ page }) => {
    await page.goto("/sources")
    const list = sourcePages(page)

    await list.row(stage.github.name).getByRole("link", { name: stage.github.name }).click()

    await expect(page).toHaveURL(pathOf(stage.github.id))
    await expect(shell(page).heading).toHaveText(stage.github.name)
  })

  test("leads to the form of a new source", async ({ page }) => {
    await page.goto("/sources")

    await sourcePages(page).newSource.click()

    await expect(page).toHaveURL(/\/sources\/new$/)
    await expect(shell(page).heading).toHaveText("New source")
  })

  test("says that there are no sources yet, with the way to the first one", async ({ page }) => {
    await page.route("**/api/sources", (route) => route.fulfill({ json: { items: [] } }))
    await page.goto("/sources")
    const list = sourcePages(page)

    await expect(list.nothing).toContainText("No sources yet")
    await expect(list.table).toHaveCount(0)

    await list.nothing.getByRole("link", { name: "New source" }).click()

    await expect(page).toHaveURL(/\/sources\/new$/)
  })

  test("has gray bars until the sources are there", async ({ page }) => {
    const letGo = await holdBack(page, "**/api/sources")
    await page.goto("/sources")
    const list = sourcePages(page)

    await expect(list.loadingList).toBeVisible()
    await expect(list.table).toHaveCount(0)
    await expect(list.nothing).toHaveCount(0)
    // The way to a new source needs no list.
    await expect(list.newSource).toBeVisible()

    letGo()

    await expect(list.row(stage.plain.name)).toBeVisible()
    await expect(list.loadingList).toHaveCount(0)
  })

  test("says when the sources could not be loaded, and tries again", async ({ page }) => {
    await page.route("**/api/sources", (route) => route.abort())
    await page.goto("/sources")
    const list = sourcePages(page)

    await expect(list.problem).toContainText(UNREACHABLE, { timeout: 15_000 })
    await expect(list.table).toHaveCount(0)

    await page.unroute("**/api/sources")
    await list.problem.getByRole("button", { name: "Try again" }).click()

    await expect(list.row(stage.plain.name)).toBeVisible()
    await expect(list.problem).toHaveCount(0)
  })

  test("shows the end of a URL until it knows where Postfly is", async ({ page, baseURL }) => {
    const letGo = await holdBack(page, "**/api/instance")
    await page.goto("/sources")
    const { cell } = sourcePages(page)
    const url = cell(stage.plain.name, 1)

    await expect(url).toHaveText(`/in/${stage.plain.slug}`)
    // Nothing to copy that is not the whole URL.
    await expect(url.getByRole("button")).toHaveCount(0)

    letGo()

    await expect(url.locator("code")).toHaveText(`${baseURL}/in/${stage.plain.slug}`)
    await expect(url.getByRole("button")).toHaveCount(1)
  })

  test("fits a phone", async ({ page }) => {
    await page.setViewportSize({ width: 390, height: 844 })
    await page.goto("/sources")
    const list = sourcePages(page)

    await expect(list.row(stage.plain.name)).toBeVisible()
    expect(await scrollsSideways(page)).toBe(false)
    await expect(list.newSource).toBeVisible()
  })
})

test.describe("the URL of a source in the list", () => {
  test.use({ permissions: ["clipboard-read", "clipboard-write"] })

  test("is copied by its button, whole", async ({ page, baseURL }) => {
    await signIn(page)
    await page.goto("/sources")
    const row = sourcePages(page).row(stage.hmac.name)
    await expect(row).toBeVisible()
    await forget(page)

    await row.getByRole("button", { name: `Copy the URL of ${stage.hmac.name}` }).click()

    await expect(
      row.getByRole("button", { name: `Copied the URL of ${stage.hmac.name}` })
    ).toBeVisible()
    expect(await copied(page)).toBe(`${baseURL}/in/${stage.hmac.slug}`)
  })
})

test.describe("the form of a new source", () => {
  test.beforeEach(async ({ page }) => {
    await signIn(page)
  })

  test("starts as a source that checks nothing and takes webhooks", async ({ page }) => {
    await page.goto("/sources/new")
    const form = sourcePages(page)

    await expect(form.name).toHaveValue("")
    await expect(form.slug).toHaveValue("")
    await expect(form.slug).toHaveAttribute("placeholder", "A random one")
    await expect(form.chosen(form.verifier)).toHaveText("None")
    await expect(form.chosen(form.dedupe)).toHaveText("By the provider's id")
    await expect(form.enabled).toBeChecked()
    // What belongs to a verifier or to a dedupe mode is there with it only.
    await expect(form.secret).toHaveCount(0)
    await expect(form.tolerance).toHaveCount(0)
    await expect(form.signature).toHaveCount(0)
    await expect(form.dedupeHeader).toHaveCount(0)
    await expect(shell(page).breadcrumbs.getByRole("listitem")).toHaveText([
      "Sources",
      "New source",
    ])
    await expect(page).toHaveTitle("New source · Postfly")
    await expect(shell(page).current).toHaveText("Sources")
  })

  test("creates a source from a name alone, and shows the page of the source", async ({
    page,
    baseURL,
  }) => {
    const name = unique("Orders")
    await page.goto("/sources/new")
    const form = sourcePages(page)
    const sent = bodiesTo(page, "/api/sources", "POST")

    await form.name.fill(name)
    await form.create.click()

    await expect(page).toHaveURL(/\/sources\/view\?id=/)
    await expect(shell(page).heading).toHaveText(name)
    await expect(form.toast).toContainText(`${name} is created.`)
    expect(sent()).toEqual([
      { name, enabled: true, verifier: "none", verifierConfig: {}, dedupeMode: "provider_id" },
    ])
    const made = await sourceOf(page.request, idInAddress(page))
    expect(made).toMatchObject({ name, verifier: "none", enabled: true, secretSet: false })
    // The slug is the one that Postfly made, and the page has the URL with it.
    await expect(form.url).toHaveText(`${baseURL}/in/${made.slug}`)

    await shell(page).breadcrumbs.getByRole("link", { name: "Sources" }).click()

    await expect(form.row(name)).toBeVisible()
  })

  test("sends what was typed, for a source with every setting", async ({ page }) => {
    const name = unique("Shop")
    const slug = aSlug()
    await page.goto("/sources/new")
    const form = sourcePages(page)
    const sent = bodiesTo(page, "/api/sources", "POST")

    await form.name.fill(name)
    await form.slug.fill(slug)
    await form.choose(form.verifier, "HMAC")
    await form.hmacHeader.fill("X-Shop-Signature")
    await form.choose(form.hash, "SHA-512")
    await form.choose(form.encoding, "Base64")
    await form.prefix.fill("v1=")
    await form.secret.fill(HMAC_SECRET)
    await form.choose(form.dedupe, "By a header")
    await form.dedupeHeader.fill("X-Shop-Request")
    await form.enabled.click()
    await form.create.click()

    await expect(shell(page).heading).toHaveText(name)
    const options = {
      header: "X-Shop-Signature",
      algorithm: "sha512",
      encoding: "base64",
      prefix: "v1=",
    }
    expect(sent()).toEqual([
      {
        name,
        slug,
        enabled: false,
        verifier: "hmac",
        verifierConfig: options,
        secret: HMAC_SECRET,
        dedupeMode: "header",
        dedupeHeader: "X-Shop-Request",
      },
    ])
    expect(await sourceOf(page.request, idInAddress(page))).toMatchObject({
      name,
      slug,
      enabled: false,
      verifier: "hmac",
      verifierConfig: options,
      secretSet: true,
      secretHint: HMAC_SECRET.slice(-4),
      dedupeMode: "header",
      dedupeHeader: "X-Shop-Request",
    })
  })

  test("has the fields of the verifier that is chosen, and says how to set it up", async ({
    page,
  }) => {
    await page.goto("/sources/new")
    const form = sourcePages(page)
    const notes = form.field("Verifier").locator('[data-slot="field-description"]')

    await expect(notes).toContainText("The slug is all that protects it")

    await form.choose(form.verifier, "GitHub")
    await expect(notes).toContainText("X-Hub-Signature-256")
    await expect(form.secret).toBeVisible()
    await expect(form.tolerance).toHaveCount(0)
    await expect(form.signature).toHaveCount(0)

    await form.choose(form.verifier, "Stripe")
    await expect(notes).toContainText("whsec_")
    await expect(notes).toContainText("Stripe-Signature")
    await expect(form.secret).toBeVisible()
    await expect(form.tolerance).toHaveAttribute("placeholder", "300")
    await expect(form.signature).toHaveCount(0)

    await form.choose(form.verifier, "HMAC")
    await expect(notes).toContainText("HMAC of the body")
    await expect(form.secret).toBeVisible()
    await expect(form.tolerance).toHaveCount(0)
    await expect(form.hmacHeader).toBeVisible()
    await expect(form.chosen(form.hash)).toHaveText("SHA-256")
    await expect(form.chosen(form.encoding)).toHaveText("Hex")
    await expect(form.prefix).toHaveValue("")

    await form.choose(form.verifier, "None")
    await expect(form.secret).toHaveCount(0)
    await expect(form.signature).toHaveCount(0)
  })

  test("offers every verifier, every hash, every encoding and every dedupe mode", async ({
    page,
  }) => {
    await page.goto("/sources/new")
    const form = sourcePages(page)
    const options = page.getByRole("listbox").getByRole("option")

    await form.verifier.click()
    await expect(options).toHaveText(["None", "GitHub", "Stripe", "HMAC"])
    await options.filter({ hasText: "HMAC" }).click()
    await expect(options).toHaveCount(0)

    await form.hash.click()
    await expect(options).toHaveText(["SHA-256", "SHA-1", "SHA-512"])
    await page.keyboard.press("Escape")
    await expect(options).toHaveCount(0)

    await form.encoding.click()
    await expect(options).toHaveText(["Hex", "Base64"])
    await page.keyboard.press("Escape")
    await expect(options).toHaveCount(0)

    await form.dedupe.click()
    await expect(options).toHaveText([
      "By the provider's id",
      "By its body",
      "By a header",
      "Not at all",
    ])
  })

  test("says what each dedupe mode means, and asks for the header of the one that has one", async ({
    page,
  }) => {
    await page.goto("/sources/new")
    const form = sourcePages(page)
    const means = form.field("Recognize a webhook that is sent twice")

    await expect(means).toContainText("the id that its provider gives it")

    await form.choose(form.dedupe, "By its body")
    await expect(means).toContainText("Two webhooks with the same bytes are one.")
    await expect(form.dedupeHeader).toHaveCount(0)

    await form.choose(form.dedupe, "By a header")
    await expect(means).toContainText("the value of a header that you name")
    await expect(form.dedupeHeader).toBeVisible()

    await form.choose(form.dedupe, "Not at all")
    await expect(means).toContainText("Every request is a new event.")
    await expect(form.dedupeHeader).toHaveCount(0)
  })

  test("keeps what was typed for one verifier while another is tried", async ({ page }) => {
    await page.goto("/sources/new")
    const form = sourcePages(page)

    await form.choose(form.verifier, "HMAC")
    await form.hmacHeader.fill("X-Signature")
    await form.choose(form.hash, "SHA-1")
    await form.choose(form.verifier, "Stripe")
    await form.tolerance.fill("90")
    await form.choose(form.verifier, "HMAC")

    await expect(form.hmacHeader).toHaveValue("X-Signature")
    await expect(form.chosen(form.hash)).toHaveText("SHA-1")

    await form.choose(form.verifier, "Stripe")

    await expect(form.tolerance).toHaveValue("90")
  })

  test("sends the options of the verifier that is chosen, and of no other", async ({ page }) => {
    const name = unique("Payments")
    await page.goto("/sources/new")
    const form = sourcePages(page)
    const sent = bodiesTo(page, "/api/sources", "POST")

    await form.name.fill(name)
    await form.choose(form.verifier, "HMAC")
    await form.hmacHeader.fill("X-Signature")
    await form.choose(form.verifier, "Stripe")
    await form.tolerance.fill("600")
    await form.secret.fill(STRIPE_SECRET)
    await form.create.click()

    await expect(shell(page).heading).toHaveText(name)
    // The tolerance is a number, as the API takes one.
    expect(sent()).toEqual([
      {
        name,
        enabled: true,
        verifier: "stripe",
        verifierConfig: { toleranceSeconds: 600 },
        secret: STRIPE_SECRET,
        dedupeMode: "provider_id",
      },
    ])
  })

  test("does not send a secret that was typed for a verifier that is not the chosen one", async ({
    page,
  }) => {
    const name = unique("Plain")
    await page.goto("/sources/new")
    const form = sourcePages(page)
    const sent = bodiesTo(page, "/api/sources", "POST")

    await form.name.fill(name)
    await form.choose(form.verifier, "GitHub")
    await form.secret.fill(GITHUB_SECRET)
    await form.choose(form.dedupe, "By a header")
    await form.dedupeHeader.fill("X-Request-Id")
    await form.choose(form.verifier, "None")
    await form.choose(form.dedupe, "By its body")
    await form.create.click()

    await expect(shell(page).heading).toHaveText(name)
    expect(sent()).toEqual([
      { name, enabled: true, verifier: "none", verifierConfig: {}, dedupeMode: "body_hash" },
    ])
  })

  test("keeps nothing of a secret that was typed, once the source is made", async ({ page }) => {
    const name = unique("Signed")
    const secret = "typed-for-a-new-source-Kd53w"
    await page.goto("/sources/new")
    const form = sourcePages(page)
    await form.name.fill(name)
    await form.choose(form.verifier, "GitHub")

    await form.secret.fill(secret)
    // The check finds a text that is there.
    expect(await inMemory(page, secret)).toBe(true)
    await form.create.click()

    await expect(shell(page).heading).toHaveText(name)
    await expect.poll(() => inMemory(page, secret)).toBe(false)
    expect((await sourceOf(page.request, idInAddress(page))).secretHint).toBe(secret.slice(-4))
  })

  test("types a secret as a password, and lets nothing fill a field in", async ({ page }) => {
    await page.goto("/sources/new")
    const form = sourcePages(page)
    await form.choose(form.verifier, "GitHub")

    await expect(form.secret).toHaveAttribute("type", "password")
    await expect(form.secret).toHaveAttribute("autocomplete", "off")
    await expect(form.name).toHaveAttribute("autocomplete", "off")
  })

  test("shows what the API says about a source without a name, at the name", async ({ page }) => {
    await page.goto("/sources/new")
    const form = sourcePages(page)

    const refusal = await refusalOf(page, "POST", () => form.create.click())

    expect(refusal.details.field).toBe("name")
    await expect(form.field("Name").getByRole("alert")).toHaveText(refusal.message)
    await expect(form.refusals).toHaveCount(1)
    await expect(form.name).toHaveAttribute("aria-invalid", "true")
    await expect(form.slug).not.toHaveAttribute("aria-invalid")
    await expect(page).toHaveURL(/\/sources\/new$/)
    // The button is there for the next try.
    await expect(form.create).toBeEnabled()
  })

  test("shows what the API says about a slug, at the slug, and takes the next try", async ({
    page,
  }) => {
    const name = unique("Taken")
    await page.goto("/sources/new")
    const form = sourcePages(page)
    await form.name.fill(name)

    await form.slug.fill("No Slug")
    const wrong = await refusalOf(page, "POST", () => form.create.click())

    expect(wrong.details.field).toBe("slug")
    await expect(form.field("Slug").getByRole("alert")).toHaveText(wrong.message)
    await expect(form.slug).toHaveAttribute("aria-invalid", "true")
    await expect(form.slug).toHaveValue("No Slug")

    await form.slug.fill(stage.plain.slug)
    const taken = await refusalOf(page, "POST", () => form.create.click())

    expect(taken.code).toBe("slug_taken")
    await expect(form.field("Slug").getByRole("alert")).toHaveText(taken.message)
    expect(taken.message).not.toBe(wrong.message)
    await expect(form.refusals).toHaveCount(1)

    await form.slug.fill(aSlug())
    await form.create.click()

    await expect(shell(page).heading).toHaveText(name)
  })

  test("shows what the API says about the options of a verifier, at the options", async ({
    page,
  }) => {
    await page.goto("/sources/new")
    const form = sourcePages(page)
    await form.name.fill(unique("Signed"))

    await form.choose(form.verifier, "HMAC")
    const hmac = await refusalOf(page, "POST", () => form.create.click())

    expect(hmac.details.field).toBe("verifierConfig")
    await expect(form.signature.getByRole("alert")).toHaveText(hmac.message)
    await expect(form.hmacHeader).toHaveAttribute("aria-invalid", "true")
    await expect(form.refusals).toHaveCount(1)

    await form.choose(form.verifier, "Stripe")
    // What was said about one verifier is still what the API said last.
    await form.tolerance.fill("soon")
    const sent = bodiesTo(page, "/api/sources", "POST")
    const stripe = await refusalOf(page, "POST", () => form.create.click())

    // What is no number goes as it was typed, and the API says what is wrong with it.
    expect(sent()[0]?.verifierConfig).toEqual({ toleranceSeconds: "soon" })
    expect(stripe.details.field).toBe("verifierConfig")
    await expect(form.field("Tolerance in seconds").getByRole("alert")).toHaveText(stripe.message)
    await expect(form.tolerance).toHaveAttribute("aria-invalid", "true")
    expect(stripe.message).not.toBe(hmac.message)
  })

  test("shows what the API says about a dedupe header that is missing, at the header", async ({
    page,
  }) => {
    await page.goto("/sources/new")
    const form = sourcePages(page)
    await form.name.fill(unique("Keyed"))
    await form.choose(form.dedupe, "By a header")

    const refusal = await refusalOf(page, "POST", () => form.create.click())

    expect(refusal.details.field).toBe("dedupeHeader")
    await expect(form.field("Dedupe header").getByRole("alert")).toHaveText(refusal.message)
    await expect(form.dedupeHeader).toHaveAttribute("aria-invalid", "true")
    await expect(form.refusals).toHaveCount(1)
  })

  test("shows below the fields what the API says about no field of the screen", async ({
    page,
  }) => {
    const words = "The source cannot be created today."
    await page.goto("/sources/new")
    const form = sourcePages(page)
    const atAField = page.getByRole("main").locator('[data-slot="field"]').getByRole("alert")
    await form.name.fill(unique("Refused"))

    await refuse(page, "**/api/sources", "POST", words)
    await form.create.click()

    await expect(form.refusals).toHaveText([words])
    await expect(atAField).toHaveCount(0)

    // About a field that is not on the screen: the secret of a source that checks nothing.
    await page.unroute("**/api/sources")
    await refuse(page, "**/api/sources", "POST", "A secret is too short.", "secret")
    await form.create.click()

    await expect(form.refusals).toHaveText(["A secret is too short."])
    await expect(atAField).toHaveCount(0)

    // And at the field once it is there.
    await form.choose(form.verifier, "GitHub")

    await expect(form.field("Secret").getByRole("alert")).toHaveText("A secret is too short.")
    await expect(form.refusals).toHaveCount(1)
  })

  test("says when Postfly could not be reached, and creates the source at the next try", async ({
    page,
  }) => {
    const name = unique("Late")
    await page.goto("/sources/new")
    const form = sourcePages(page)
    await form.name.fill(name)

    await page.route("**/api/sources", (route) => route.abort())
    await form.create.click()

    await expect(form.refusals).toContainText(UNREACHABLE)
    await expect(form.name).toHaveValue(name)

    await page.unroute("**/api/sources")
    await form.create.click()

    await expect(shell(page).heading).toHaveText(name)
    await expect(form.refusals).toHaveCount(0)
  })

  test("keeps its button off while the answer is on its way", async ({ page }) => {
    const name = unique("Slow")
    const letGo = await holdBack(page, "**/api/sources")
    await page.goto("/sources/new")
    const form = sourcePages(page)
    const sent = bodiesTo(page, "/api/sources", "POST")
    await form.name.fill(name)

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
    await page.goto("/sources/new")
    const form = sourcePages(page)

    await form.name.fill(name)
    await form.name.press("Enter")

    await expect(shell(page).heading).toHaveText(name)
  })

  test("is left with Cancel, and creates nothing", async ({ page }) => {
    const before = (await allSources(page.request)).length
    await page.goto("/sources/new")
    const form = sourcePages(page)
    await form.name.fill(unique("Never"))

    await form.cancel.click()

    await expect(page).toHaveURL(/\/sources$/)
    await expect(form.row(stage.plain.name)).toBeVisible()
    expect(await allSources(page.request)).toHaveLength(before)
  })

  test("fits a phone", async ({ page }) => {
    await page.setViewportSize({ width: 390, height: 844 })
    await page.goto("/sources/new")
    const form = sourcePages(page)

    await form.choose(form.verifier, "HMAC")
    await form.choose(form.dedupe, "By a header")

    await expect(form.create).toBeVisible()
    expect(await scrollsSideways(page)).toBe(false)
  })
})

test.describe("the page of a source", () => {
  test.beforeEach(async ({ page }) => {
    await signIn(page)
  })

  test("says what the source is, and where its webhooks go", async ({ page, baseURL }) => {
    await page.goto(pathOf(stage.plain.id))
    const source = sourcePages(page)

    await expect(shell(page).heading).toHaveText(stage.plain.name)
    await expect(source.status).toHaveText("EnabledVerifier: None")
    await expect(source.url).toHaveText(`${baseURL}/in/${stage.plain.slug}`)
    await expect(shell(page).breadcrumbs.getByRole("listitem")).toHaveText([
      "Sources",
      stage.plain.name,
    ])
    await expect(page).toHaveTitle("Source · Postfly")
    await expect(shell(page).current).toHaveText("Sources")
    // Nothing is wrong with it.
    await expect(source.sendTo).not.toContainText("refuses every webhook")
    await expect(source.sendTo).not.toContainText("is not enabled")
  })

  test("names the verifier of each source", async ({ page }) => {
    const { status } = sourcePages(page)

    await page.goto(pathOf(stage.github.id))
    await expect(status).toHaveText("EnabledVerifier: GitHub")

    await page.goto(pathOf(stage.stripe.id))
    await expect(status).toHaveText("EnabledVerifier: Stripe")

    await page.goto(pathOf(stage.hmac.id))
    await expect(status).toHaveText("EnabledVerifier: HMAC")
  })

  test("asks for its source once, for the page and for the breadcrumbs", async ({ page }) => {
    const asked = requestsTo(page, `/api/sources/${stage.plain.id}`)
    await page.goto(pathOf(stage.plain.id))

    await expect(shell(page).breadcrumbs.getByRole("listitem")).toHaveText([
      "Sources",
      stage.plain.name,
    ])
    await expect(shell(page).heading).toHaveText(stage.plain.name)
    expect(asked).toHaveLength(1)
  })

  test("leads to the events of the source", async ({ page }) => {
    await page.goto(pathOf(stage.plain.id))
    const source = sourcePages(page)

    await source.events.click()

    await expect(page).toHaveURL(`/events?source=${stage.plain.id}`)

    await page.goBack()
    await source.sendTo.getByRole("link", { name: "the events of this source" }).click()

    await expect(page).toHaveURL(`/events?source=${stage.plain.id}`)
  })

  test("says where to set the address that the URL starts with", async ({ page }) => {
    await page.goto(pathOf(stage.plain.id))
    const link = sourcePages(page).sendTo.getByRole("link", { name: "POSTFLY_PUBLIC_URL" })

    await expect(link).toHaveAttribute("href", /\/docs\/configuration\.md#the-public-url$/)
    await expect(link).toHaveAttribute("target", "_blank")
    await expect(link).toHaveAttribute("rel", "noreferrer")
  })

  test("says that a source which is not enabled stores nothing", async ({ page, baseURL }) => {
    await page.goto(pathOf(stage.off.id))
    const source = sourcePages(page)

    await expect(source.status).toHaveText("DisabledVerifier: None")
    await expect(source.sendTo).toContainText(
      "The source is not enabled, so it answers every webhook with 404 and stores nothing."
    )
    await expect(source.enabled).not.toBeChecked()
    // And so it is.
    const answer = await page.request.post(`${baseURL}/in/${stage.off.slug}`, { data: "{}" })
    expect(answer.status()).toBe(404)
  })

  test("says that a source without a secret refuses every webhook", async ({ page }) => {
    await page.goto(pathOf(stage.unsigned.id))
    const source = sourcePages(page)

    await expect(source.status).toHaveText("EnabledNo secretVerifier: GitHub")
    await expect(source.sendTo).toContainText(
      "The source has no secret, so it refuses every webhook. Give it one in the settings below."
    )
    await expect(source.field("Secret")).toContainText("The source has no secret")
    // Not a source that has one.
    await page.goto(pathOf(stage.github.id))
    await expect(source.status).toHaveText("EnabledVerifier: GitHub")
    await expect(source.sendTo).not.toContainText("has no secret")
  })

  test("has gray bars until the source is there", async ({ page }) => {
    const letGo = await holdBack(page, `**/api/sources/${stage.plain.id}`)
    await page.goto(pathOf(stage.plain.id))
    const source = sourcePages(page)

    await expect(source.loading).toBeVisible()
    await expect(source.url).toHaveCount(0)
    await expect(source.save).toHaveCount(0)
    // The breadcrumbs have the id of the address until the name is known.
    await expect(shell(page).breadcrumbs.getByRole("listitem")).toHaveText([
      "Sources",
      shortId(stage.plain.id),
    ])

    letGo()

    await expect(shell(page).heading).toHaveText(stage.plain.name)
    await expect(source.loading).toHaveCount(0)
  })

  test("has gray bars in the place of the URL until it knows where Postfly is", async ({
    page,
    baseURL,
  }) => {
    const letGo = await holdBack(page, "**/api/instance")
    await page.goto(pathOf(stage.plain.id))
    const source = sourcePages(page)
    const bars = source.sendTo.getByRole("status", { name: "Loading the URL" })

    await expect(bars).toBeVisible()
    await expect(source.sendTo.getByRole("alert")).toHaveCount(0)
    await expect(source.url).toHaveCount(0)
    // The settings do not wait for it.
    await expect(source.name).toHaveValue(stage.plain.name)

    letGo()

    await expect(source.url).toHaveText(`${baseURL}/in/${stage.plain.slug}`)
    await expect(bars).toHaveCount(0)
  })

  test("has its settings while it waits for where Postfly is, and says when that fails", async ({
    page,
    baseURL,
  }) => {
    await page.route("**/api/instance", (route) => route.abort())
    await page.goto(pathOf(stage.plain.id))
    const source = sourcePages(page)

    await expect(source.name).toHaveValue(stage.plain.name)
    await expect(source.sendTo.getByRole("alert")).toContainText(UNREACHABLE, { timeout: 15_000 })
    await expect(source.sendTo.getByRole("status")).toHaveCount(0)
    await expect(source.url).toHaveCount(0)
    await expect(source.example).toHaveCount(0)

    await page.unroute("**/api/instance")
    await source.sendTo.getByRole("button", { name: "Try again" }).click()

    await expect(source.url).toHaveText(`${baseURL}/in/${stage.plain.slug}`)
  })

  test("says when the source could not be loaded, and tries again", async ({ page }) => {
    await page.route(`**/api/sources/${stage.plain.id}`, (route) => route.abort())
    await page.goto(pathOf(stage.plain.id))
    const source = sourcePages(page)

    await expect(source.problem).toContainText(UNREACHABLE, { timeout: 15_000 })
    await expect(source.problem.getByRole("link", { name: "Back to the sources" })).toBeVisible()

    await page.unroute(`**/api/sources/${stage.plain.id}`)
    await source.problem.getByRole("button", { name: "Try again" }).click()

    await expect(shell(page).heading).toHaveText(stage.plain.name)
    await expect(source.problem).toHaveCount(0)
  })

  test("says that there is no such source, in the words of the API, and asks once", async ({
    page,
  }) => {
    await page.clock.install()
    const nobody = randomUUID()
    const asked = requestsTo(page, `/api/sources/${nobody}`)
    await page.goto(pathOf(nobody))
    const source = sourcePages(page)

    await expect(source.problem).toContainText("There is no source with this id.")
    await expect(source.problem.getByRole("button", { name: "Try again" })).toHaveCount(0)
    await expect(source.save).toHaveCount(0)
    await page.clock.fastForward(30_000)
    await comeBack(page)
    await page.clock.fastForward(30_000)
    expect(asked).toHaveLength(1)

    await source.problem.getByRole("link", { name: "Back to the sources" }).click()

    await expect(page).toHaveURL(/\/sources$/)
  })

  test("shows what the API says about an id that is none", async ({ page }) => {
    const answer = await page.request.get("/api/sources/not-an-id")
    const { error } = (await answer.json()) as { error: { message: string } }
    await page.goto("/sources/view?id=not-an-id")
    const source = sourcePages(page)

    await expect(source.problem).toContainText(error.message)
    await expect(source.problem.getByRole("button", { name: "Try again" })).toHaveCount(0)
    await expect(shell(page).breadcrumbs.getByRole("listitem")).toHaveText(["Sources", "not-an-id"])
  })

  test("says that an address without an id names no source, and asks nothing", async ({ page }) => {
    const asked: string[] = []
    page.on("request", (request) => {
      if (new URL(request.url()).pathname.startsWith("/api/sources")) {
        asked.push(request.url())
      }
    })
    await page.goto("/sources/view")
    const source = sourcePages(page)

    await expect(source.problem).toContainText("This address names no source.")
    await expect(shell(page).breadcrumbs.getByRole("listitem")).toHaveText(["Sources", "Source"])
    expect(asked).toEqual([])

    // An id with nothing in it is none either.
    await page.goto("/sources/view?id=")

    await expect(source.problem).toContainText("This address names no source.")
    expect(asked).toEqual([])

    await source.problem.getByRole("link", { name: "Back to the sources" }).click()

    await expect(page).toHaveURL(/\/sources$/)
  })

  test("says that its source is gone when somebody else deleted it", async ({ page }) => {
    const gone = await createSource(page.request)
    await page.goto(pathOf(gone.id))
    const source = sourcePages(page)
    await expect(shell(page).heading).toHaveText(gone.name)

    await send(page.request, "DELETE", `/api/sources/${gone.id}`)
    await comeBack(page)

    // Not the source of the last answer, with settings to save for nothing.
    await expect(source.problem).toContainText("There is no source with this id.")
    await expect(source.save).toHaveCount(0)
    await expect(source.remove).toHaveCount(0)
    await expect(shell(page).breadcrumbs.getByRole("listitem")).toHaveText([
      "Sources",
      shortId(gone.id),
    ])
  })

  test("shows a source with a verifier that the app does not know, without an example", async ({
    page,
  }) => {
    const one = await sourceOf(page.request, stage.github.id)
    await page.route(`**/api/sources/${stage.github.id}`, (route) =>
      route.fulfill({ json: { ...one, verifier: "paddle", verifierConfig: { region: "eu" } } })
    )
    await page.goto(pathOf(stage.github.id))
    const source = sourcePages(page)

    await expect(source.status).toHaveText("EnabledVerifier: paddle")
    await expect(source.sendTo).toContainText(
      "Postfly has no example for the verifier of this source."
    )
    await expect(source.example).toHaveCount(0)
    await expect(source.url).toBeVisible()
    // The verifier stays what it is, and a change of something else does not name it.
    await expect(source.chosen(source.verifier)).toHaveText("paddle")
    await expect(source.save).toBeDisabled()
    // Nothing is said about how to set it up: the app has no words for it.
    await expect(source.field("Verifier").locator('[data-slot="field-description"]')).toHaveText("")
    // It is one of the choices, so that it can be chosen again after a look at another one.
    await source.verifier.click()
    await expect(page.getByRole("listbox").getByRole("option")).toHaveText([
      "None",
      "GitHub",
      "Stripe",
      "HMAC",
      "paddle",
    ])
  })

  test("fits a phone, with an example that has long lines", async ({ page }) => {
    await page.setViewportSize({ width: 390, height: 844 })
    await page.goto(pathOf(stage.stripe.id))
    const source = sourcePages(page)

    await expect(source.example).toBeVisible()
    await expect(source.remove).toBeVisible()
    expect(await scrollsSideways(page)).toBe(false)
    // The long lines are there to scroll to, inside their box, with the keyboard too.
    expect(await source.example.evaluate((box) => box.scrollWidth > box.clientWidth)).toBe(true)
    await expect(source.example).toHaveAttribute("tabindex", "0")
    await source.example.focus()
    await expect(source.example).toBeFocused()
    // The URL goes on in the next line, so its box is no stop of its own for the keyboard.
    expect(await source.url.evaluate((box) => box.scrollWidth > box.clientWidth)).toBe(false)
    await expect(source.url).not.toHaveAttribute("tabindex")
  })
})

test.describe("the request to try a source with", () => {
  test.use({ permissions: ["clipboard-read", "clipboard-write"] })

  test.beforeEach(async ({ page }) => {
    await signIn(page)
  })

  test("is stored by a source that checks nothing, as it is on the page", async ({
    page,
    baseURL,
  }) => {
    await page.goto(pathOf(stage.plain.id))
    const source = sourcePages(page)

    await expect(source.example).toHaveText(
      [
        `curl -X POST '${baseURL}/in/${stage.plain.slug}' \\`,
        `  -H 'Content-Type: application/json' \\`,
        `  -d '${EXAMPLE_BODY}'`,
      ].join("\n")
    )
    await expect(source.sendTo).toContainText("Run this in a terminal. Postfly answers with")
    const { id = "" } = answerOf(run((await source.example.textContent()) ?? ""))

    expect(await eventOf(page.request, id)).toMatchObject({
      sourceId: stage.plain.id,
      verified: false,
    })
    const body = await page.request.get(`/api/events/${id}/body`)
    expect(await body.text()).toBe(EXAMPLE_BODY)
  })

  for (const { verifier, secret, signs } of [
    { verifier: "github", secret: GITHUB_SECRET, signs: "as GitHub signs" },
    { verifier: "stripe", secret: STRIPE_SECRET, signs: "as Stripe signs" },
    { verifier: "hmac", secret: HMAC_SECRET, signs: "as this source expects" },
  ] as const) {
    test(`is signed for a ${verifier} source, and stored once it has the secret`, async ({
      page,
      baseURL,
    }) => {
      const tried = stage[verifier]
      await page.goto(pathOf(tried.id))
      const source = sourcePages(page)

      await expect(source.sendTo).toContainText(
        "with the secret of the source in its first line. " +
          `It signs the request ${signs}, with openssl.`
      )
      const example = (await source.example.textContent()) ?? ""
      expect(example).toContain(`curl -X POST '${baseURL}/in/${tried.slug}' \\`)
      // No answer of the API has the secret, so the page has none to show.
      expect(example).not.toContain(secret)
      const before = await eventsOf(page.request, tried)

      // As it is, with a secret that is not the one of the source, it is refused.
      expect(answerOf(run(example)).error?.code).toBe("signature_invalid")
      expect(await eventsOf(page.request, tried)).toBe(before)

      const { id = "" } = answerOf(run(withSecret(example, secret)))

      expect(await eventOf(page.request, id)).toMatchObject({ sourceId: tried.id, verified: true })
      const body = await page.request.get(`/api/events/${id}/body`)
      expect(await body.text()).toBe(EXAMPLE_BODY)
    })
  }

  test("is signed as the options of an HMAC source say", async ({ page }) => {
    await page.goto(pathOf(stage.hmac.id))
    const example = (await sourcePages(page).example.textContent()) ?? ""

    expect(example).toContain(`openssl dgst -sha512 -hmac "$SECRET" -binary | openssl base64 -A`)
    expect(example).toContain(`-H 'X-Shop-Signature: v1='"$SIGNATURE" \\`)
  })

  test("is signed with the options that an HMAC source has by itself", async ({ page }) => {
    const secret = "e2e-hex-secret-9dKp"
    const hex = await createSource(page.request, {
      verifier: "hmac",
      verifierConfig: { header: "X-Signature" },
      secret,
    })
    await page.goto(pathOf(hex.id))
    const example = (await sourcePages(page).example.textContent()) ?? ""

    expect(example).toContain(`openssl dgst -sha256 -hmac "$SECRET" | sed 's/^.* //'`)
    expect(example).toContain(`-H 'X-Signature: '"$SIGNATURE" \\`)
    const { id = "" } = answerOf(run(withSecret(example, secret)))
    expect(await eventOf(page.request, id)).toMatchObject({ sourceId: hex.id, verified: true })
  })

  test("is one word for the shell, whatever the source has in its options", async ({ page }) => {
    const secret = "e2e-quote-secret-2mWx"
    const odd = await createSource(page.request, {
      verifier: "hmac",
      verifierConfig: { header: "X-Signature", prefix: "it's $(id) `id` " },
      secret,
    })
    await page.goto(pathOf(odd.id))
    const example = (await sourcePages(page).example.textContent()) ?? ""

    // The prefix arrives as it is, and nothing of it is run: Postfly finds the signature.
    const { id = "" } = answerOf(run(withSecret(example, secret)))
    expect(await eventOf(page.request, id)).toMatchObject({ sourceId: odd.id, verified: true })
  })

  test("is stored once by a source that knows a webhook by its body, and the page says so", async ({
    page,
  }) => {
    const once = await createSource(page.request, { dedupeMode: "body_hash" })
    await page.goto(pathOf(once.id))
    const source = sourcePages(page)

    await expect(source.sendTo).toContainText(
      "This source knows a webhook by its body, so it stores this request once."
    )
    const example = (await source.example.textContent()) ?? ""
    const first = answerOf(run(example)).id
    const second = answerOf(run(example)).id

    expect(first).toBeDefined()
    expect(second).toBe(first)
    expect(await eventsOf(page.request, once)).toBe(1)
    // No such note for a source that stores every request.
    await page.goto(pathOf(stage.plain.id))
    await expect(source.example).toBeVisible()
    await expect(source.sendTo).not.toContainText("stores this request once")
  })

  test("is copied as it is on the screen", async ({ page }) => {
    await page.goto(pathOf(stage.stripe.id))
    const source = sourcePages(page)
    await expect(source.example).toBeVisible()
    await forget(page)

    await source.copyExample.click()

    await expect(source.copyExample).toHaveText("Copied the command")
    expect(await copied(page)).toBe(await source.example.textContent())
  })

  test("has the URL next to it, which is copied whole", async ({ page, baseURL }) => {
    await page.goto(pathOf(stage.stripe.id))
    const source = sourcePages(page)
    await expect(source.url).toBeVisible()
    await forget(page)

    await source.copyUrl.click()

    await expect(source.copyUrl).toHaveText("Copied the URL")
    expect(await copied(page)).toBe(`${baseURL}/in/${stage.stripe.slug}`)
  })
})

test.describe("the settings of a source", () => {
  test.beforeEach(async ({ page }) => {
    await signIn(page)
  })

  test("show the source as it is, and never its secret", async ({ page }) => {
    await page.goto(pathOf(stage.hmac.id))
    const form = sourcePages(page)

    await expect(form.name).toHaveValue(stage.hmac.name)
    await expect(form.slug).toHaveValue(stage.hmac.slug)
    await expect(form.chosen(form.verifier)).toHaveText("HMAC")
    await expect(form.hmacHeader).toHaveValue("X-Shop-Signature")
    await expect(form.chosen(form.hash)).toHaveText("SHA-512")
    await expect(form.chosen(form.encoding)).toHaveText("Base64")
    await expect(form.prefix).toHaveValue("v1=")
    await expect(form.secret).toHaveValue("")
    await expect(form.field("Secret")).toContainText(
      `The source has a secret. It ends in ${HMAC_SECRET.slice(-4)}. ` +
        "Enter another one to replace it."
    )
    await expect(form.chosen(form.dedupe)).toHaveText("By a header")
    await expect(form.dedupeHeader).toHaveValue("X-Shop-Request")
    await expect(form.enabled).toBeChecked()
    expect(await page.content()).not.toContain(HMAC_SECRET)
    // Nothing to save, and nothing to take back.
    await expect(form.save).toBeDisabled()
    await expect(form.discard).toHaveCount(0)
  })

  test("show the tolerance of a Stripe source", async ({ page }) => {
    await page.goto(pathOf(stage.stripe.id))
    const form = sourcePages(page)

    await expect(form.tolerance).toHaveValue("600")
    await expect(form.field("Tolerance in seconds")).toContainText("300 seconds if this is empty.")
  })

  test("send the field that was changed, and no other", async ({ page }) => {
    const source = await createSource(page.request, {
      verifier: "github",
      secret: GITHUB_SECRET,
      dedupeMode: "body_hash",
    })
    const name = unique("Renamed")
    await page.goto(pathOf(source.id))
    const form = sourcePages(page)
    const sent = bodiesTo(page, `/api/sources/${source.id}`, "PATCH")
    await expect(form.name).toHaveValue(source.name)

    await form.name.fill(name)
    await expect(form.discard).toBeVisible()
    await form.save.click()

    await expect(form.toast).toContainText("The changes are saved.")
    expect(sent()).toEqual([{ name }])
    // The page has the new name wherever it has the name.
    await expect(shell(page).heading).toHaveText(name)
    await expect(shell(page).breadcrumbs.getByRole("listitem")).toHaveText(["Sources", name])
    await expect(form.name).toHaveValue(name)
    await expect(form.save).toBeDisabled()
    await expect(form.discard).toHaveCount(0)
    expect(await sourceOf(page.request, source.id)).toMatchObject({
      name,
      slug: source.slug,
      verifier: "github",
      secretSet: true,
      dedupeMode: "body_hash",
    })

    // And the list has it without being asked for it.
    await shell(page).breadcrumbs.getByRole("link", { name: "Sources" }).click()

    await expect(form.row(name)).toBeVisible()
    await expect(form.row(source.name)).toHaveCount(0)
  })

  test("give the source another URL with another slug", async ({ page, baseURL }) => {
    const source = await createSource(page.request)
    const slug = aSlug()
    await page.goto(pathOf(source.id))
    const form = sourcePages(page)
    const sent = bodiesTo(page, `/api/sources/${source.id}`, "PATCH")
    await expect(form.url).toHaveText(`${baseURL}/in/${source.slug}`)

    await form.slug.fill(slug)
    // The URL is the one that works, until the change is saved.
    await expect(form.url).toHaveText(`${baseURL}/in/${source.slug}`)
    await form.save.click()

    await expect(form.url).toHaveText(`${baseURL}/in/${slug}`)
    await expect(form.example).toContainText(`curl -X POST '${baseURL}/in/${slug}' \\`)
    expect(sent()).toEqual([{ slug }])
    const old = await page.request.post(`/in/${source.slug}`, { data: "{}" })
    expect(old.status()).toBe(404)
    await sendWebhook(page.request, { ...source, slug })
  })

  test("take a secret that was typed, and show how it ends and no more", async ({ page }) => {
    const source = await createSource(page.request, { verifier: "github" })
    const secret = "typed-secret-Qm4x"
    await page.goto(pathOf(source.id))
    const form = sourcePages(page)
    const sent = bodiesTo(page, `/api/sources/${source.id}`, "PATCH")
    await expect(form.status).toContainText("No secret")

    await form.secret.fill(secret)
    await form.save.click()

    await expect(form.toast).toContainText("The changes are saved.")
    expect(sent()).toEqual([{ secret }])
    await expect(form.secret).toHaveValue("")
    await expect(form.field("Secret")).toContainText("The source has a secret. It ends in Qm4x.")
    await expect(form.status).toHaveText("EnabledVerifier: GitHub")
    await expect(form.sendTo).not.toContainText("has no secret")
    expect(await page.content()).not.toContain(secret)
    // It is the secret of the source from now on.
    await sendWebhook(page.request, source, "{}", {
      "X-Hub-Signature-256": `sha256=${signatureOf(secret, "{}")}`,
    })
  })

  test("keep nothing of a secret that was typed, once it is saved or taken back", async ({
    page,
  }) => {
    const source = await createSource(page.request, { verifier: "github" })
    const saved = "typed-and-saved-Zq81x"
    const takenBack = "typed-and-taken-back-Rm27c"
    await page.goto(pathOf(source.id))
    const form = sourcePages(page)

    await form.secret.fill(saved)
    expect(await inMemory(page, saved)).toBe(true)
    await form.save.click()

    await expect(form.toast).toContainText("The changes are saved.")
    await expect(form.secret).toHaveValue("")
    await expect.poll(() => inMemory(page, saved)).toBe(false)

    await form.secret.fill(takenBack)
    expect(await inMemory(page, takenBack)).toBe(true)
    await form.discard.click()

    await expect(form.secret).toHaveValue("")
    await expect.poll(() => inMemory(page, takenBack)).toBe(false)
  })

  test("take back what was typed, and send nothing", async ({ page }) => {
    await page.goto(pathOf(stage.github.id))
    const form = sourcePages(page)
    const sent = bodiesTo(page, `/api/sources/${stage.github.id}`, "PATCH")
    await expect(form.name).toHaveValue(stage.github.name)

    await form.name.fill("Something else")
    await form.secret.fill("never-sent")
    await form.choose(form.dedupe, "Not at all")
    await form.enabled.click()
    await expect(form.save).toBeEnabled()
    await form.discard.click()

    await expect(form.name).toHaveValue(stage.github.name)
    await expect(form.secret).toHaveValue("")
    await expect(form.chosen(form.dedupe)).toHaveText("By the provider's id")
    await expect(form.enabled).toBeChecked()
    await expect(form.save).toBeDisabled()
    await expect(form.discard).toHaveCount(0)
    expect(sent()).toEqual([])
  })

  test("have nothing to save when what was typed is what the source has", async ({ page }) => {
    await page.goto(pathOf(stage.plain.id))
    const form = sourcePages(page)
    await expect(form.name).toHaveValue(stage.plain.name)

    await form.name.fill("Something else")
    await expect(form.save).toBeEnabled()
    await form.name.fill(stage.plain.name)

    await expect(form.save).toBeDisabled()
  })

  test("show what the API says at the field that it names, and keep what was typed", async ({
    page,
    baseURL,
  }) => {
    const source = await createSource(page.request)
    await page.goto(pathOf(source.id))
    const form = sourcePages(page)
    await expect(form.slug).toHaveValue(source.slug)

    await form.slug.fill(stage.plain.slug)
    const refusal = await refusalOf(page, "PATCH", () => form.save.click())

    expect(refusal.details.field).toBe("slug")
    await expect(form.field("Slug").getByRole("alert")).toHaveText(refusal.message)
    await expect(form.slug).toHaveAttribute("aria-invalid", "true")
    await expect(form.slug).toHaveValue(stage.plain.slug)
    await expect(form.refusals).toHaveCount(1)
    await expect(form.toast).toHaveCount(0)
    // The source is what it was.
    await expect(form.url).toHaveText(`${baseURL}/in/${source.slug}`)
    await expect(form.save).toBeEnabled()

    await form.discard.click()

    await expect(form.refusals).toHaveCount(0)
    await expect(form.slug).toHaveValue(source.slug)
    await expect(form.slug).not.toHaveAttribute("aria-invalid")
  })

  test("show below the fields what the API says about no field of the screen", async ({ page }) => {
    const words = "The source cannot be changed today."
    const source = await createSource(page.request)
    await page.goto(pathOf(source.id))
    const form = sourcePages(page)
    await expect(form.name).toHaveValue(source.name)
    await refuse(page, `**/api/sources/${source.id}`, "PATCH", words)

    await form.name.fill("Something else")
    await form.save.click()

    await expect(form.refusals).toHaveText([words])
    await expect(
      page.getByRole("main").locator('[data-slot="field"]').getByRole("alert")
    ).toHaveCount(0)
    await expect(form.name).toHaveValue("Something else")
  })

  test("say when Postfly could not be reached, and save at the next try", async ({ page }) => {
    const source = await createSource(page.request)
    const name = unique("Late")
    await page.goto(pathOf(source.id))
    const form = sourcePages(page)
    await expect(form.name).toHaveValue(source.name)
    await page.route(`**/api/sources/${source.id}`, (route) =>
      route.request().method() === "PATCH" ? route.abort() : route.continue()
    )

    await form.name.fill(name)
    await form.save.click()

    await expect(form.refusals).toContainText(UNREACHABLE)
    await expect(form.name).toHaveValue(name)

    await page.unroute(`**/api/sources/${source.id}`)
    await form.save.click()

    await expect(shell(page).heading).toHaveText(name)
    await expect(form.refusals).toHaveCount(0)
  })

  test("turn a source off and on again", async ({ page }) => {
    const source = await createSource(page.request)
    await page.goto(pathOf(source.id))
    const form = sourcePages(page)
    const sent = bodiesTo(page, `/api/sources/${source.id}`, "PATCH")
    await expect(form.status).toHaveText("EnabledVerifier: None")

    await form.enabled.click()
    await form.save.click()

    await expect(form.status).toHaveText("DisabledVerifier: None")
    await expect(form.sendTo).toContainText("The source is not enabled")
    await expect(form.enabled).not.toBeChecked()
    expect(sent()).toEqual([{ enabled: false }])
    expect((await page.request.post(`/in/${source.slug}`, { data: "{}" })).status()).toBe(404)

    await form.enabled.click()
    await form.save.click()

    await expect(form.status).toHaveText("EnabledVerifier: None")
    await expect(form.sendTo).not.toContainText("is not enabled")
    expect(sent()).toEqual([{ enabled: false }, { enabled: true }])
    await sendWebhook(page.request, source)
  })

  test("give a source another verifier, with its options and its secret", async ({
    page,
    baseURL,
  }) => {
    const source = await createSource(page.request)
    const secret = "e2e-new-verifier-7Hq"
    await page.goto(pathOf(source.id))
    const form = sourcePages(page)
    const sent = bodiesTo(page, `/api/sources/${source.id}`, "PATCH")
    await expect(form.chosen(form.verifier)).toHaveText("None")

    await form.choose(form.verifier, "HMAC")
    await form.hmacHeader.fill("X-Sig")
    await form.secret.fill(secret)
    // The request to try the source with is the one for the source as it is.
    await expect(form.example).not.toContainText("X-Sig")
    await form.save.click()

    await expect(form.status).toHaveText("EnabledVerifier: HMAC")
    expect(sent()).toEqual([
      {
        verifier: "hmac",
        verifierConfig: { header: "X-Sig", algorithm: "sha256", encoding: "hex" },
        secret,
      },
    ])
    await expect(form.example).toContainText(`-H 'X-Sig: '"$SIGNATURE" \\`)
    const example = (await form.example.textContent()) ?? ""
    expect(example).toContain(`curl -X POST '${baseURL}/in/${source.slug}' \\`)
    const { id = "" } = answerOf(run(withSecret(example, secret)))
    expect(await eventOf(page.request, id)).toMatchObject({ verified: true })

    await form.choose(form.verifier, "None")
    await form.save.click()

    await expect(form.status).toHaveText("EnabledVerifier: None")
    expect(sent()[1]).toEqual({ verifier: "none", verifierConfig: {} })
    await expect(form.secret).toHaveCount(0)
    await expect(form.example).not.toContainText("SIGNATURE")
  })

  test("replace the options of a verifier as a whole", async ({ page }) => {
    const source = await createSource(page.request, {
      verifier: "hmac",
      verifierConfig: { header: "X-Signature", prefix: "sha256=" },
      secret: HMAC_SECRET,
    })
    await page.goto(pathOf(source.id))
    const form = sourcePages(page)
    const sent = bodiesTo(page, `/api/sources/${source.id}`, "PATCH")
    await expect(form.chosen(form.hash)).toHaveText("SHA-256")

    await form.choose(form.hash, "SHA-1")
    await form.save.click()

    await expect(form.toast).toContainText("The changes are saved.")
    // With the header and the prefix that stay, and without a secret that nobody typed.
    expect(sent()).toEqual([
      {
        verifierConfig: {
          header: "X-Signature",
          algorithm: "sha1",
          encoding: "hex",
          prefix: "sha256=",
        },
      },
    ])
    await expect(form.chosen(form.hash)).toHaveText("SHA-1")
    await expect(form.example).toContainText("openssl dgst -sha1 -hmac")

    await form.prefix.fill("")
    await form.save.click()

    await expect(form.example).toContainText(`-H 'X-Signature: '"$SIGNATURE" \\`)
    expect(sent()[1]).toEqual({
      verifierConfig: { header: "X-Signature", algorithm: "sha1", encoding: "hex" },
    })
    expect((await sourceOf(page.request, source.id)).secretSet).toBe(true)
  })

  test("leave the tolerance of a Stripe source to Postfly when the field is emptied", async ({
    page,
  }) => {
    const source = await createSource(page.request, {
      verifier: "stripe",
      verifierConfig: { toleranceSeconds: 600 },
      secret: STRIPE_SECRET,
    })
    await page.goto(pathOf(source.id))
    const form = sourcePages(page)
    const sent = bodiesTo(page, `/api/sources/${source.id}`, "PATCH")
    await expect(form.tolerance).toHaveValue("600")

    await form.tolerance.fill("")
    await form.save.click()

    await expect(form.toast).toContainText("The changes are saved.")
    expect(sent()).toEqual([{ verifierConfig: {} }])
    await expect(form.tolerance).toHaveValue("")

    await form.tolerance.fill("0")
    const refusal = await refusalOf(page, "PATCH", () => form.save.click())

    expect(sent()[1]).toEqual({ verifierConfig: { toleranceSeconds: 0 } })
    await expect(form.field("Tolerance in seconds").getByRole("alert")).toHaveText(refusal.message)
  })

  test("change how a source knows a webhook, with the header of the mode that has one", async ({
    page,
  }) => {
    const source = await createSource(page.request)
    await page.goto(pathOf(source.id))
    const form = sourcePages(page)
    const sent = bodiesTo(page, `/api/sources/${source.id}`, "PATCH")
    await expect(form.chosen(form.dedupe)).toHaveText("By the provider's id")

    await form.choose(form.dedupe, "By a header")
    await form.dedupeHeader.fill("X-Request-Id")
    await form.save.click()

    await expect(form.toast).toContainText("The changes are saved.")
    expect(sent()).toEqual([{ dedupeMode: "header", dedupeHeader: "X-Request-Id" }])
    await expect(form.dedupeHeader).toHaveValue("X-Request-Id")

    await form.dedupeHeader.fill("X-Order-Id")
    await form.save.click()

    await expect(form.save).toBeDisabled()
    expect(sent()[1]).toEqual({ dedupeHeader: "X-Order-Id" })

    await form.choose(form.dedupe, "By its body")
    await form.save.click()

    await expect(form.sendTo).toContainText("stores this request once")
    // The header goes with its mode, and the API takes it away by itself.
    expect(sent()[2]).toEqual({ dedupeMode: "body_hash" })
    expect(await sourceOf(page.request, source.id)).toMatchObject({
      dedupeMode: "body_hash",
      dedupeHeader: null,
    })
  })

  test("leave what somebody else changed meanwhile", async ({ page }) => {
    const source = await createSource(page.request)
    const theirs = unique("Theirs")
    await page.goto(pathOf(source.id))
    const form = sourcePages(page)
    const sent = bodiesTo(page, `/api/sources/${source.id}`, "PATCH")
    await expect(form.name).toHaveValue(source.name)

    await form.choose(form.dedupe, "Not at all")
    await send(page.request, "PATCH", `/api/sources/${source.id}`, { name: theirs })
    await comeBack(page)
    // The page knows of the other change, and the form has what was there when the typing began.
    await expect(shell(page).heading).toHaveText(theirs)
    await expect(form.name).toHaveValue(source.name)
    await form.save.click()

    await expect(form.toast).toContainText("The changes are saved.")
    expect(sent()).toEqual([{ dedupeMode: "none" }])
    expect(await sourceOf(page.request, source.id)).toMatchObject({
      name: theirs,
      dedupeMode: "none",
    })
    await expect(form.name).toHaveValue(theirs)
  })

  test("keep their button off while the answer is on its way", async ({ page }) => {
    const source = await createSource(page.request)
    const name = unique("Slow")
    await page.goto(pathOf(source.id))
    const form = sourcePages(page)
    const sent = bodiesTo(page, `/api/sources/${source.id}`, "PATCH")
    await expect(form.name).toHaveValue(source.name)
    let letGo = () => {}
    const held = new Promise<void>((resolve) => (letGo = resolve))
    await page.route(`**/api/sources/${source.id}`, async (route) => {
      if (route.request().method() === "PATCH") {
        await held
      }
      await route.continue()
    })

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
    const source = await createSource(page.request)
    const name = unique("Typed")
    await page.goto(pathOf(source.id))
    const form = sourcePages(page)
    await expect(form.name).toHaveValue(source.name)

    await form.name.fill(name)
    await form.name.press("Enter")

    await expect(shell(page).heading).toHaveText(name)
  })

  test("are those of the source of the address, and nothing of another one", async ({ page }) => {
    // From one source to another without a new page, as a link of the app leads there.
    const goTo = (source: Source) =>
      page.evaluate((path) => window.history.pushState(null, "", path), pathOf(source.id))
    // The page knows the other source already, so nothing waits in between.
    await page.goto(pathOf(stage.off.id))
    const form = sourcePages(page)
    await expect(form.name).toHaveValue(stage.off.name)
    await goTo(stage.plain)
    await expect(form.name).toHaveValue(stage.plain.name)
    const sent = bodiesTo(page, `/api/sources/${stage.off.id}`, "PATCH")

    await form.name.fill("Typed for another source")
    await goTo(stage.off)

    await expect(shell(page).heading).toHaveText(stage.off.name)
    await expect(form.name).toHaveValue(stage.off.name)
    await expect(form.save).toBeDisabled()
    await expect(form.discard).toHaveCount(0)
    expect(sent()).toEqual([])
  })
})

test.describe("a secret that Postfly makes", () => {
  test.use({ permissions: ["clipboard-read", "clipboard-write"] })

  test.beforeEach(async ({ page }) => {
    await signIn(page)
  })

  const rotations = (page: Page, source: Source) =>
    requestsTo(page, `/api/sources/${source.id}/rotate-secret`)

  test("is asked for first, and not made when the question is called off", async ({ page }) => {
    const source = await createSource(page.request, { verifier: "github", secret: GITHUB_SECRET })
    await page.goto(pathOf(source.id))
    const form = sourcePages(page)
    const asked = rotations(page, source)

    await form.makeSecret.click()

    await expect(form.secretDialog).toContainText("Make a new secret")
    await expect(form.secretDialog).toContainText(
      "The secret that the source has now stops working at once"
    )
    await expect(form.newSecret).toHaveCount(0)

    await form.secretDialog.getByRole("button", { name: "Cancel" }).click()

    await expect(form.secretDialog).toHaveCount(0)
    expect(asked).toHaveLength(0)
    expect((await sourceOf(page.request, source.id)).secretHint).toBe(GITHUB_SECRET.slice(-4))
  })

  test("does not warn about a secret that stops working when the source has none", async ({
    page,
  }) => {
    await page.goto(pathOf(stage.unsigned.id))
    const form = sourcePages(page)

    await form.makeSecret.click()

    await expect(form.secretDialog).toContainText(
      "Postfly makes a secret for this source and shows it once."
    )
    await expect(form.secretDialog).not.toContainText("stops working")
  })

  test("is not offered for a source that checks nothing", async ({ page }) => {
    await page.goto(pathOf(stage.plain.id))
    const form = sourcePages(page)

    await expect(form.save).toBeVisible()
    await expect(form.makeSecret).toHaveCount(0)
  })

  test("is shown once, and is the secret of the source from then on", async ({ page }) => {
    const source = await createSource(page.request, { verifier: "github", secret: GITHUB_SECRET })
    await page.goto(pathOf(source.id))
    const form = sourcePages(page)
    const asked = rotations(page, source)
    const signed = (secret: string) => ({
      "X-Hub-Signature-256": `sha256=${signatureOf(secret, "{}")}`,
    })

    await form.makeSecret.click()
    await form.confirmSecret.click()

    await expect(form.secretDialog).toContainText("The new secret")
    await expect(form.secretDialog).toContainText("Postfly does not show it again.")
    const secret = (await form.newSecret.textContent()) ?? ""
    expect(secret.length).toBeGreaterThanOrEqual(32)
    expect(asked).toHaveLength(1)
    expect(asked[0]?.method).toBe("POST")

    await sendWebhook(page.request, source, "{}", signed(secret))
    const old = await page.request.post(`/in/${source.slug}`, {
      data: "{}",
      headers: { "Content-Type": "application/json", ...signed(GITHUB_SECRET) },
    })
    expect(old.status()).toBe(401)

    await form.done.click()

    await expect(form.secretDialog).toHaveCount(0)
    expect(await page.content()).not.toContain(secret)
    await expect(form.secret).toHaveValue("")
    // The page knows how the new secret ends, and no more.
    await expect(form.field("Secret")).toContainText(`It ends in ${secret.slice(-4)}.`)

    // The next question is a new one: it does not have the answer to the last.
    await form.makeSecret.click()

    await expect(form.secretDialog).toContainText("Make a new secret")
    await expect(form.newSecret).toHaveCount(0)
    expect(await page.content()).not.toContain(secret)
    expect(asked).toHaveLength(1)
  })

  test("is in the memory of the page while it is shown, and no longer", async ({ page }) => {
    const source = await createSource(page.request, { verifier: "github" })
    await page.goto(pathOf(source.id))
    const form = sourcePages(page)
    await form.makeSecret.click()
    await form.confirmSecret.click()
    await expect(form.newSecret).toBeVisible()
    const secret = (await form.newSecret.textContent()) ?? ""
    // The check finds a text that is there.
    expect(await inMemory(page, secret)).toBe(true)

    await form.done.click()

    await expect(form.secretDialog).toHaveCount(0)
    await expect.poll(() => inMemory(page, secret)).toBe(false)
  })

  test("is copied by its button", async ({ page }) => {
    const source = await createSource(page.request, { verifier: "github" })
    await page.goto(pathOf(source.id))
    const form = sourcePages(page)
    await form.makeSecret.click()
    await form.confirmSecret.click()
    await expect(form.newSecret).toBeVisible()
    await forget(page)

    await form.copySecret.click()

    await expect(form.copySecret).toHaveText("Copied the secret")
    expect(await copied(page)).toBe(await form.newSecret.textContent())
  })

  test("takes the note that the source has no secret away", async ({ page }) => {
    const source = await createSource(page.request, { verifier: "stripe" })
    await page.goto(pathOf(source.id))
    const form = sourcePages(page)
    await expect(form.status).toHaveText("EnabledNo secretVerifier: Stripe")

    await form.makeSecret.click()
    await form.confirmSecret.click()
    await expect(form.newSecret).toBeVisible()
    await form.done.click()

    await expect(form.status).toHaveText("EnabledVerifier: Stripe")
    await expect(form.sendTo).not.toContainText("has no secret")
    await expect(form.field("Secret")).toContainText("The source has a secret.")
  })

  test("is not lost by a click next to it", async ({ page }) => {
    const source = await createSource(page.request, { verifier: "github" })
    await page.goto(pathOf(source.id))
    const form = sourcePages(page)
    await form.makeSecret.click()
    await form.confirmSecret.click()
    await expect(form.newSecret).toBeVisible()
    const secret = await form.newSecret.textContent()

    await page.mouse.click(5, 5)
    await page.mouse.click(5, 400)

    await expect(form.newSecret).toHaveText(secret ?? "")
    // And there is no cross to close it by mistake: the one way out says that it is done.
    await expect(form.secretDialog.getByRole("button")).toHaveText(["Copy the secret", "Done"])
  })

  test("leaves what was typed into the settings as it is", async ({ page }) => {
    const source = await createSource(page.request, { verifier: "github" })
    await page.goto(pathOf(source.id))
    const form = sourcePages(page)
    await expect(form.name).toHaveValue(source.name)
    await form.name.fill("Typed before the secret")

    await form.makeSecret.click()
    await form.confirmSecret.click()
    await expect(form.newSecret).toBeVisible()
    await form.done.click()

    await expect(form.name).toHaveValue("Typed before the secret")
    await expect(form.save).toBeEnabled()
    // The form itself was not sent by the button inside it.
    await expect(shell(page).heading).toHaveText(source.name)
  })

  test("shows what the API says when it refuses, and stays to be asked for again", async ({
    page,
  }) => {
    const words = "No secret can be made today."
    const source = await createSource(page.request, { verifier: "github" })
    await page.goto(pathOf(source.id))
    const form = sourcePages(page)
    await refuse(page, `**/api/sources/${source.id}/rotate-secret`, "POST", words)

    await form.makeSecret.click()
    await form.confirmSecret.click()

    await expect(form.secretDialog.getByRole("alert")).toHaveText(words)
    await expect(form.newSecret).toHaveCount(0)
    await expect(form.confirmSecret).toBeEnabled()

    // What was said about the last try is not there for the next question.
    await form.secretDialog.getByRole("button", { name: "Cancel" }).click()
    await form.makeSecret.click()

    await expect(form.secretDialog).toContainText("Make a new secret")
    await expect(form.secretDialog.getByRole("alert")).toHaveCount(0)

    await page.unroute(`**/api/sources/${source.id}/rotate-secret`)
    await form.confirmSecret.click()

    await expect(form.newSecret).toBeVisible()
  })

  test("keeps its button off while the answer is on its way", async ({ page }) => {
    const source = await createSource(page.request, { verifier: "github" })
    const letGo = await holdBack(page, `**/api/sources/${source.id}/rotate-secret`)
    await page.goto(pathOf(source.id))
    const form = sourcePages(page)
    const asked = rotations(page, source)

    await form.makeSecret.click()
    await form.confirmSecret.click()

    await expect(form.confirmSecret).toBeDisabled()
    expect(asked).toHaveLength(1)

    letGo()

    await expect(form.newSecret).toBeVisible()
    expect(asked).toHaveLength(1)
  })
})

test.describe("deleting a source", () => {
  test.beforeEach(async ({ page }) => {
    await signIn(page)
  })

  const deletions = (page: Page, source: Source) => {
    const sent = requestsTo(page, `/api/sources/${source.id}`)
    return () => sent.filter((request) => request.method === "DELETE").length
  }

  test("is asked for first, and not done when the question is called off", async ({ page }) => {
    const source = await createSource(page.request)
    await page.goto(pathOf(source.id))
    const form = sourcePages(page)
    const deleted = deletions(page, source)

    await expect(form.remove).toBeVisible()
    await expect(page.getByRole("main")).toContainText(
      "A deleted source takes its connections, its events and their deliveries with it."
    )
    await form.remove.click()

    await expect(form.deleteDialog).toContainText(`Delete ${source.name}?`)
    await expect(form.deleteDialog).toContainText("Nothing brings them back.")

    await form.deleteDialog.getByRole("button", { name: "Cancel" }).click()

    await expect(form.deleteDialog).toHaveCount(0)
    expect(deleted()).toBe(0)
    expect((await sourceOf(page.request, source.id)).name).toBe(source.name)
    await expect(page).toHaveURL(pathOf(source.id))
  })

  test("is not done by a click next to the question, or by the key that closes it", async ({
    page,
  }) => {
    const source = await createSource(page.request)
    await page.goto(pathOf(source.id))
    const form = sourcePages(page)
    const deleted = deletions(page, source)

    await form.remove.click()
    await expect(form.deleteDialog).toBeVisible()
    await page.mouse.click(5, 5)

    await expect(form.deleteDialog).toBeVisible()

    await page.keyboard.press("Escape")

    await expect(form.deleteDialog).toHaveCount(0)
    expect(deleted()).toBe(0)
  })

  test("takes the source away with its events, and leads to the list", async ({ page }) => {
    const source = await createSource(page.request)
    const event = await sendWebhook(page.request, source)
    await page.goto(pathOf(source.id))
    const form = sourcePages(page)
    await expect(shell(page).heading).toHaveText(source.name)
    const asked = requestsTo(page, `/api/sources/${source.id}`)

    await form.remove.click()
    await form.confirmDelete.click()

    await expect(page).toHaveURL(/\/sources$/)
    await expect(form.toast).toContainText(`${source.name} is deleted.`)
    await expect(form.row(stage.plain.name)).toBeVisible()
    await expect(form.row(source.name)).toHaveCount(0)
    await expect(form.problem).toHaveCount(0)
    expect((await page.request.get(`/api/sources/${source.id}`)).status()).toBe(404)
    expect((await page.request.get(`/api/events/${event}`)).status()).toBe(404)
    // Nothing asked for the source after it was gone.
    expect(asked.map((request) => request.method)).toEqual(["DELETE"])
  })

  test("leaves nothing of the source for the way back to its page", async ({ page }) => {
    const source = await createSource(page.request)
    await page.goto(pathOf(source.id))
    const form = sourcePages(page)
    await expect(shell(page).heading).toHaveText(source.name)
    await form.remove.click()
    await form.confirmDelete.click()
    await expect(page).toHaveURL(/\/sources$/)
    await expect(form.row(stage.plain.name)).toBeVisible()
    const letGo = await holdBack(page, `**/api/sources/${source.id}`)

    await page.goBack()

    // Not the source as the page had it last: it is asked for, and the API knows of none.
    await expect(form.loading).toBeVisible()
    await expect(page.getByRole("main")).not.toContainText(source.name)
    await expect(shell(page).breadcrumbs.getByRole("listitem")).toHaveText([
      "Sources",
      shortId(source.id),
    ])

    letGo()

    await expect(form.problem).toContainText("There is no source with this id.")
  })

  test("takes its failed deliveries off the number in the sidebar at once", async ({ page }) => {
    const request = page.request
    const hook = await startDestination()
    try {
      const source = await createSource(request)
      const destination = await createDestination(request, hook.url("/fail"))
      await createConnection(request, source, destination, { retryPolicy: { maxAttempts: 1 } })
      const event = await sendWebhook(request, source)
      await expect
        .poll(() => deliveryStates(request, event), { timeout: 20_000 })
        .toEqual(["FAILED"])
      const stats = (await (await request.get("/api/stats")).json()) as {
        failed: { total: number }
      }
      const before = stats.failed.total
      await page.goto(pathOf(source.id))
      const form = sourcePages(page)
      const count = shell(page).failedCount.locator('[aria-hidden="true"]')
      await expect(count).toHaveText(String(before))
      // The sidebar has just asked, so it does not ask by itself for the next 5 seconds.
      const asked = page.waitForResponse((response) => response.url().endsWith("/api/stats"))
      await comeBack(page)
      await (await asked).finished()

      await form.remove.click()
      await form.confirmDelete.click()

      await expect(page).toHaveURL(/\/sources$/)
      // The number is one less, or gone with the last failed delivery.
      await expect(count).toHaveText(before > 1 ? [String(before - 1)] : [], { timeout: 2_000 })
    } finally {
      await hook.close()
    }
  })

  test("shows what the API says when it refuses, and stays at the source", async ({ page }) => {
    const words = "The source cannot be deleted today."
    const source = await createSource(page.request)
    await page.goto(pathOf(source.id))
    const form = sourcePages(page)
    await expect(shell(page).heading).toHaveText(source.name)
    await refuse(page, `**/api/sources/${source.id}`, "DELETE", words)

    await form.remove.click()
    await form.confirmDelete.click()

    await expect(form.deleteDialog.getByRole("alert")).toHaveText(words)
    await expect(form.confirmDelete).toBeEnabled()
    await expect(page).toHaveURL(pathOf(source.id))
    await expect(form.toast).toHaveCount(0)

    // What was said about the last try is not there for the next question.
    await form.deleteDialog.getByRole("button", { name: "Cancel" }).click()
    await form.remove.click()

    await expect(form.deleteDialog).toContainText(`Delete ${source.name}?`)
    await expect(form.deleteDialog.getByRole("alert")).toHaveCount(0)
  })

  test("keeps its button off while the answer is on its way", async ({ page }) => {
    const source = await createSource(page.request)
    await page.goto(pathOf(source.id))
    const form = sourcePages(page)
    const deleted = deletions(page, source)
    await expect(shell(page).heading).toHaveText(source.name)
    let letGo = () => {}
    const held = new Promise<void>((resolve) => (letGo = resolve))
    await page.route(`**/api/sources/${source.id}`, async (route) => {
      if (route.request().method() === "DELETE") {
        await held
      }
      await route.continue()
    })

    await form.remove.click()
    await form.confirmDelete.click()

    await expect(form.confirmDelete).toBeDisabled()
    expect(deleted()).toBe(1)

    letGo()

    await expect(page).toHaveURL(/\/sources$/)
    expect(deleted()).toBe(1)
  })
})

test.describe("a visitor who is sent to the sign-in page from a source", () => {
  test("is back at the source after the sign-in", async ({ page }) => {
    await page.goto(pathOf(stage.github.id))
    await expect(page).toHaveURL(/\/login\?next=/)
    expect(new URL(page.url()).searchParams.get("next")).toBe(pathOf(stage.github.id))

    const form = authPage(page)
    await form.email.fill(ADMIN.email)
    await form.password.fill(ADMIN.password)
    await form.login.click()

    await expect(page).toHaveURL(pathOf(stage.github.id))
    await expect(shell(page).heading).toHaveText(stage.github.name)
  })

  test("is back at the form of a new source after the sign-in", async ({ page }) => {
    await page.goto("/sources/new")
    await expect(page).toHaveURL(/\/login\?next=\/sources\/new$/)

    const form = authPage(page)
    await form.email.fill(ADMIN.email)
    await form.password.fill(ADMIN.password)
    await form.login.click()

    await expect(page).toHaveURL(/\/sources\/new$/)
    await expect(sourcePages(page).create).toBeVisible()
  })
})
