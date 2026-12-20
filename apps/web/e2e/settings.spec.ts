import { expect, test } from "@playwright/test"

import { send, signIn } from "./support/admin"
import { bodiesTo, holdBack, refuse, requestsTo } from "./support/auth"
import { copied, forget, inMemory, scrollsSideways, SMALL_PHONE } from "./support/browser"
import { unique } from "./support/data"
import { allKeys, createKey, settingsPage, statusWith } from "./support/settings"
import { shell } from "./support/shell"

const PATH = "/settings"
const UNREACHABLE = "Postfly could not be reached."
/** What a key looks like: `pf_` and 43 letters and digits. */
const A_KEY = /^pf_[A-Za-z0-9]{43}$/

test.beforeEach(async ({ page }) => {
  await signIn(page)
})

test.describe("the list of API keys", () => {
  test("has every key, the newest first, the revoked ones too", async ({ page }) => {
    const request = page.request
    const used = await createKey(request)
    const revoked = await createKey(request)
    await send(request, "DELETE", `/api/api-keys/${revoked.id}`)
    const unused = await createKey(request)
    expect(await statusWith(request, used.key)).toBe(200)
    const listed = await allKeys(request)
    await page.goto(PATH)
    const settings = settingsPage(page)

    await expect(page).toHaveTitle("Settings · Postfly")
    await expect(shell(page).heading).toHaveText("Settings")
    await expect(settings.rows).toHaveCount(listed.length)
    await expect(settings.rows.locator("td:first-child")).toHaveText(listed.map((key) => key.name))

    await expect(settings.cell(unused.name, 1)).toHaveText(`${unused.prefix}…`)
    expect(unused.key.startsWith(unused.prefix)).toBe(true)
    await expect(settings.cell(unused.name, 2)).toHaveText("Active")
    await expect(settings.cell(unused.name, 3).locator("time")).toHaveAttribute(
      "datetime",
      unused.createdAt
    )
    await expect(settings.cell(unused.name, 4)).toHaveText("Never")
    await expect(settings.revoke(unused.name)).toBeVisible()

    const usedAt = listed.find((key) => key.id === used.id)?.lastUsedAt
    expect(usedAt).not.toBeNull()
    await expect(settings.cell(used.name, 4).locator("time")).toHaveAttribute(
      "datetime",
      usedAt ?? ""
    )
    // Created when it was created, whenever it was used.
    await expect(settings.cell(used.name, 3).locator("time")).toHaveAttribute(
      "datetime",
      used.createdAt
    )

    const revokedAt = listed.find((key) => key.id === revoked.id)?.revokedAt ?? ""
    await expect(settings.cell(revoked.name, 2)).toContainText("Revoked")
    await expect(settings.cell(revoked.name, 2).locator("time")).toHaveAttribute(
      "datetime",
      revokedAt
    )
    await expect(settings.revoke(revoked.name)).toHaveCount(0)
  })

  test("is where the API keys of the menu lead, at the top", async ({ page }) => {
    await page.goto(`${PATH}#api-keys`)
    const settings = settingsPage(page)

    await expect(settings.keys).toHaveAttribute("id", "api-keys")
    await expect(settings.create).toBeInViewport()
  })

  test("leads to the guide", async ({ page }) => {
    await page.goto(PATH)
    const settings = settingsPage(page)

    await expect(settings.guide).toHaveAttribute("href", /\/docs\/api\.md#an-api-key$/)
    await expect(settings.guide).toHaveAttribute("target", "_blank")
  })

  test("says when there are no keys", async ({ page }) => {
    await page.route("**/api/api-keys", (route) =>
      route.request().method() === "GET" ? route.fulfill({ json: { items: [] } }) : route.continue()
    )
    await page.goto(PATH)
    const settings = settingsPage(page)

    await expect(settings.nothing).toContainText("No API keys yet")
    await expect(settings.table).toHaveCount(0)
    await expect(settings.create).toBeVisible()
  })

  test("shows the words of the API when it refuses the list", async ({ page }) => {
    await refuse(page, "**/api/api-keys", "GET", "The keys are refused for the test.")
    await page.goto(PATH)
    const settings = settingsPage(page)

    await expect(settings.problem).toHaveText("The keys are refused for the test.")
    await expect(settings.problem.getByRole("button", { name: "Try again" })).toHaveCount(0)
  })

  test("says when the list could not be loaded, and tries again", async ({ page }) => {
    await page.route("**/api/api-keys", (route) => route.abort())
    await page.goto(PATH)
    const settings = settingsPage(page)

    await expect(settings.problem).toContainText(UNREACHABLE, { timeout: 15_000 })

    await page.unroute("**/api/api-keys")
    await settings.problem.getByRole("button", { name: "Try again" }).click()

    await expect(settings.table).toBeVisible()
    await expect(settings.problem).toHaveCount(0)
  })

  test("fits the width of a phone", async ({ page }) => {
    await createKey(page.request, unique("A key with a name that is far too long for a phone"))
    // The widest status, whatever the tests before have left.
    const revoked = await createKey(page.request, unique("A revoked key with a name far too long"))
    await send(page.request, "DELETE", `/api/api-keys/${revoked.id}`)
    await page.setViewportSize(SMALL_PHONE)
    await page.goto(PATH)
    const settings = settingsPage(page)

    await expect(settings.table).toBeVisible()
    await expect(settings.instance.locator("dl")).toBeVisible()
    expect(await scrollsSideways(page)).toBe(false)
    expect(
      await settings.tableBox.evaluate((box) => box.scrollWidth <= box.clientWidth),
      "the table scrolls sideways"
    ).toBe(true)
  })
})

test.describe("a new API key", () => {
  test.use({ permissions: ["clipboard-read", "clipboard-write"] })

  test("is shown once, and works", async ({ page }) => {
    const name = unique("Deploy script")
    const sent = bodiesTo(page, "/api/api-keys", "POST")
    await page.goto(PATH)
    const settings = settingsPage(page)

    await settings.create.click()
    await expect(settings.dialog.getByRole("heading")).toHaveText("Create an API key")
    await settings.name.fill(name)
    await settings.send.click()

    await expect(settings.dialog.getByRole("heading")).toHaveText("The new API key")
    await expect(settings.dialog).toContainText("Postfly does not show it again.")
    await expect(settings.dialog).toContainText(
      "A program sends it with every request, in the header Authorization: Bearer <key>."
    )
    const key = (await settings.newKey.textContent()) ?? ""
    expect(key).toMatch(A_KEY)
    expect(sent()).toEqual([{ name }])
    expect(await statusWith(page.request, key)).toBe(200)
    // In the list behind the question, by its start alone.
    await expect(settings.rowBehind(name)).toContainText(key.slice(0, 8))
    await expect(settings.rowBehind(name)).not.toContainText(key)

    await settings.done.click()

    await expect(settings.dialog).toHaveCount(0)
    await expect(settings.cell(name, 2)).toHaveText("Active")
    expect(await page.content()).not.toContain(key)

    // The next question is a new one: an empty form, without the answer to the last.
    await settings.create.click()

    await expect(settings.dialog.getByRole("heading")).toHaveText("Create an API key")
    await expect(settings.name).toHaveValue("")
    await expect(settings.newKey).toHaveCount(0)
    expect(await page.content()).not.toContain(key)
    expect(sent()).toHaveLength(1)
  })

  test("is in the memory of the page while it is shown, and no longer", async ({ page }) => {
    await page.goto(PATH)
    const settings = settingsPage(page)
    await settings.create.click()
    await settings.name.fill(unique("Key"))
    await settings.send.click()
    await expect(settings.newKey).toBeVisible()
    const key = (await settings.newKey.textContent()) ?? ""
    // The check finds a text that is there.
    expect(await inMemory(page, key)).toBe(true)

    await settings.done.click()

    await expect(settings.dialog).toHaveCount(0)
    await expect.poll(() => inMemory(page, key)).toBe(false)
  })

  test("is copied by its button", async ({ page }) => {
    await page.goto(PATH)
    const settings = settingsPage(page)
    await settings.create.click()
    await settings.name.fill(unique("Key"))
    await settings.send.click()
    await expect(settings.newKey).toBeVisible()
    await forget(page)

    await settings.copyKey.click()

    await expect(settings.copyKey).toHaveText("Copied the key")
    expect(await copied(page)).toBe(await settings.newKey.textContent())
  })

  test("stays on the screen after a click next to it", async ({ page }) => {
    await page.goto(PATH)
    const settings = settingsPage(page)
    await settings.create.click()
    await settings.name.fill(unique("Key"))
    await settings.send.click()
    await expect(settings.newKey).toBeVisible()

    await page.mouse.click(5, 5)

    await expect(settings.newKey).toBeVisible()
    await expect(settings.dialog.getByRole("button", { name: "Close" })).toHaveCount(0)
  })

  test("is not made when the question is cancelled", async ({ page }) => {
    const sent = requestsTo(page, "/api/api-keys")
    await page.goto(PATH)
    const settings = settingsPage(page)

    await settings.create.click()
    await settings.name.fill(unique("Key"))
    await settings.cancel.click()

    await expect(settings.dialog).toHaveCount(0)
    expect(sent.filter((request) => request.method === "POST")).toEqual([])
  })

  test("gets the words of the API at its name", async ({ page }) => {
    await page.goto(PATH)
    const settings = settingsPage(page)

    await settings.create.click()
    await settings.name.fill("   ")
    await settings.send.click()

    await expect(settings.nameField).toContainText("Give the API key a name.")
    await expect(settings.nameField).toHaveAttribute("data-invalid", "true")
    await expect(settings.name).toHaveAttribute("aria-invalid", "true")
    await expect(settings.newKey).toHaveCount(0)
  })

  test("gets the words of the API below the field when they are about no field", async ({
    page,
  }) => {
    await refuse(page, "**/api/api-keys", "POST", "Refused for the test.")
    await page.goto(PATH)
    const settings = settingsPage(page)

    await settings.create.click()
    await settings.name.fill(unique("Key"))
    await settings.send.click()

    await expect(settings.refused).toHaveText("Refused for the test.")
    await expect(settings.nameField).not.toHaveAttribute("data-invalid", "true")
  })

  test("keeps its button off while the answer is on its way", async ({ page }) => {
    await page.goto(PATH)
    const settings = settingsPage(page)
    const letGo = await holdBack(page, "**/api/api-keys")

    await settings.create.click()
    await settings.name.fill(unique("Key"))
    await settings.send.click()

    await expect(settings.send).toBeDisabled()
    letGo()
    await expect(settings.newKey).toBeVisible()
  })
})

test.describe("a revocation", () => {
  test("asks first, and keeps the key when it is cancelled", async ({ page }) => {
    const key = await createKey(page.request)
    const sent = requestsTo(page, `/api/api-keys/${key.id}`)
    await page.goto(PATH)
    const settings = settingsPage(page)

    await settings.revoke(key.name).click()

    await expect(settings.alert.getByRole("heading")).toHaveText(`Revoke ${key.name}?`)
    await settings.cancelRevoke.click()

    await expect(settings.alert).toHaveCount(0)
    expect(sent).toEqual([])
    expect(await statusWith(page.request, key.key)).toBe(200)
  })

  test("lets nobody in with the key, which stays in the list", async ({ page }) => {
    const key = await createKey(page.request)
    await page.goto(PATH)
    const settings = settingsPage(page)

    await settings.revoke(key.name).click()
    await settings.confirmRevoke.click()

    await expect(settings.toast).toContainText(`${key.name} is revoked.`)
    await expect(settings.alert).toHaveCount(0)
    await expect(settings.cell(key.name, 2)).toContainText("Revoked")
    await expect(settings.revoke(key.name)).toHaveCount(0)
    expect(await statusWith(page.request, key.key)).toBe(401)
  })

  test("shows the words of the API when it refuses, until it is asked again", async ({ page }) => {
    const key = await createKey(page.request)
    await refuse(page, `**/api/api-keys/${key.id}`, "DELETE", "Refused for the test.")
    await page.goto(PATH)
    const settings = settingsPage(page)

    await settings.revoke(key.name).click()
    await settings.confirmRevoke.click()

    await expect(settings.revokeRefusal).toHaveText("Refused for the test.")
    await expect(settings.confirmRevoke).toBeEnabled()
    await settings.cancelRevoke.click()
    await expect(settings.alert).toHaveCount(0)

    await settings.revoke(key.name).click()
    await expect(settings.alert).toBeVisible()
    await expect(settings.revokeRefusal).toHaveCount(0)
  })

  test("keeps its button off while the answer is on its way", async ({ page }) => {
    const key = await createKey(page.request)
    await page.goto(PATH)
    const settings = settingsPage(page)
    const letGo = await holdBack(page, `**/api/api-keys/${key.id}`)

    await settings.revoke(key.name).click()
    await settings.confirmRevoke.click()

    await expect(settings.confirmRevoke).toBeDisabled()
    letGo()
    await expect(settings.alert).toHaveCount(0)
  })
})

test.describe("what the instance is", () => {
  test("is its version, its public URL and how long it keeps an event", async ({
    page,
    baseURL,
  }) => {
    const instance = (await (await page.request.get("/api/instance")).json()) as {
      version: string
      publicUrl: string
      retentionDays: number
    }
    await page.goto(PATH)
    const settings = settingsPage(page)

    await expect(settings.fact("Version")).toHaveText(instance.version)
    await expect(settings.fact("Public URL").locator("code")).toHaveText(baseURL ?? "")
    await expect(settings.fact("Public URL").getByRole("link")).toHaveAttribute(
      "href",
      /\/docs\/configuration\.md#the-public-url$/
    )
    // Nothing sets the days for the tests.
    expect(instance.retentionDays).toBe(90)
    await expect(settings.fact("Old events").locator("span")).toHaveText("Deleted after 90 days")
    await expect(settings.fact("Old events").getByRole("link")).toHaveAttribute(
      "href",
      /\/docs\/configuration\.md#old-events$/
    )
  })

  test("shows the words of the API when it refuses", async ({ page }) => {
    await refuse(page, "**/api/instance", "GET", "The instance is refused for the test.")
    await page.goto(PATH)
    const settings = settingsPage(page)

    await expect(settings.instance.getByRole("alert")).toHaveText(
      "The instance is refused for the test."
    )
    // The keys are there all the same.
    await expect(settings.table).toBeVisible()
  })
})
