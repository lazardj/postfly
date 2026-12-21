import { expect, test as setup } from "@playwright/test"

import { ADMIN, signIn } from "./support/admin"
import { authPage, holdBack, requestsTo } from "./support/auth"
import { shell } from "./support/shell"

// The Postfly of the tests is new: it has no admin. These tests go through its setup, in this
// order, and the last ones find the admin that every other test signs in as.
setup.describe.configure({ mode: "serial" })

const SETUP = "/api/auth/setup"

setup.describe("a new instance", () => {
  setup("says that it has no admin", async ({ request }) => {
    const session = await (await request.get("/api/auth/session")).json()

    expect(session).toEqual({ setupRequired: true, user: null })
  })

  for (const path of ["/events", "/", "/settings#api-keys", "/login", "/login?next=/sources"]) {
    setup(`sends a visitor from ${path} to the setup`, async ({ page }) => {
      await page.goto(path)

      await expect(page).toHaveURL(/\/setup$/)
      await expect(authPage(page).heading).toHaveText("Create the admin account")
    })
  }

  setup("has a setup page with the logo, three fields and a button", async ({ page }) => {
    await page.goto("/setup")
    const { heading, logo, card, email, password, confirm, create, errors } = authPage(page)

    await expect(page).toHaveTitle("Setup · Postfly")
    await expect(heading).toHaveText("Create the admin account")
    await expect(logo).toHaveCount(1)
    // The logo stands above the card.
    const top = async (locator: typeof logo) => (await locator.boundingBox())?.y ?? 0
    expect(await top(logo)).toBeLessThan(await top(card))
    await expect(card.locator("input")).toHaveCount(3)
    await expect(email).toHaveAttribute("type", "email")
    await expect(password).toHaveAttribute("type", "password")
    await expect(confirm).toHaveAttribute("type", "password")
    // A password manager is told that this is a new password, for this address.
    await expect(email).toHaveAttribute("autocomplete", "username")
    await expect(password).toHaveAttribute("autocomplete", "new-password")
    await expect(confirm).toHaveAttribute("autocomplete", "new-password")
    await expect(create).toBeEnabled()
    await expect(errors).toHaveCount(0)
    // No sidebar: nobody is signed in.
    await expect(shell(page).sidebar).toHaveCount(0)
    await expect(shell(page).trigger).toHaveCount(0)
  })

  setup("does not send two passwords that differ", async ({ page }) => {
    await page.goto("/setup")
    const sent = requestsTo(page, SETUP)
    const { email, password, confirm, create, errors } = authPage(page)

    await email.fill(ADMIN.email)
    await password.fill(ADMIN.password)
    await confirm.fill(ADMIN.password + "x")
    await create.click()

    await expect(errors).toHaveText(["The two passwords are not the same."])
    await expect(confirm).toHaveAttribute("aria-invalid", "true")
    await expect(confirm).toBeFocused()
    await expect(page).toHaveURL(/\/setup$/)

    // As long as the first one, and the same but for upper and lower case.
    await password.fill(ADMIN.password)
    await confirm.fill(ADMIN.password.toUpperCase())
    await create.click()

    await expect(errors).toHaveText(["The two passwords are not the same."])
    await expect(confirm).toBeFocused()
    expect(sent).toEqual([])

    // Typed the same, they are sent, and the complaint makes room for what the API says.
    await confirm.fill(ADMIN.password.slice(0, 5))
    await password.fill(ADMIN.password.slice(0, 5))
    await create.click()

    await expect(errors).toHaveText(["The password is too short. It needs at least 12 characters."])
    await expect(confirm).not.toHaveAttribute("aria-invalid", "true")
    expect(sent).toHaveLength(1)
  })

  setup("shows at the password what the API says about it", async ({ page }) => {
    await page.goto("/setup")
    const { email, password, confirm, create, errors } = authPage(page)

    await email.fill(ADMIN.email)
    await password.fill("too short")
    await confirm.fill("too short")
    await create.click()

    await expect(errors).toHaveText(["The password is too short. It needs at least 12 characters."])
    await expect(password).toHaveAttribute("aria-invalid", "true")
    await expect(password).toBeFocused()
    await expect(email).not.toHaveAttribute("aria-invalid", "true")
    // The words stand at the field that they are about.
    const field = page.locator('[data-slot="field"]').filter({ has: password })
    await expect(field.locator('[data-slot="field-error"]')).toHaveCount(1)
    await expect(field).toContainText("12 to 128 characters.")
    await expect(create).toBeEnabled()
    await expect(page).toHaveURL(/\/setup$/)
  })

  setup("shows at the email address what the API says about it", async ({ page }) => {
    await page.goto("/setup")
    const { email, password, confirm, create, errors } = authPage(page)

    await email.fill(`${"a".repeat(250)}@example.test`)
    await password.fill(ADMIN.password)
    await confirm.fill(ADMIN.password)
    await create.click()

    await expect(errors).toHaveText([
      "The email address is too long. It can have up to 254 characters.",
    ])
    await expect(email).toHaveAttribute("aria-invalid", "true")
    await expect(email).toBeFocused()
    await expect(password).not.toHaveAttribute("aria-invalid", "true")
    const field = page.locator('[data-slot="field"]').filter({ has: email })
    await expect(field.locator('[data-slot="field-error"]')).toHaveCount(1)
  })

  setup("still has no admin after all that", async ({ request }) => {
    const session = await (await request.get("/api/auth/session")).json()

    expect(session).toEqual({ setupRequired: true, user: null })
  })

  setup("gets its admin, who is signed in and at the events", async ({ page }) => {
    await page.goto("/setup")
    const sent = requestsTo(page, SETUP)
    const letGo = await holdBack(page, `**${SETUP}`)
    const { email, password, confirm, create } = authPage(page)

    await email.fill(ADMIN.email)
    await password.fill(ADMIN.password)
    await confirm.fill(ADMIN.password)
    await create.click()

    // While the answer is on its way, the button cannot be pressed a second time.
    await expect(create).toBeDisabled()
    await create.click({ force: true })
    letGo()

    await expect(page).toHaveURL(/\/dashboard$/)
    await expect(shell(page).heading).toHaveText("Dashboard")
    await expect(shell(page).userButton).toContainText(ADMIN.email)
    // One request, with the address, the password once, and the CSRF token of the cookie.
    expect(sent).toHaveLength(1)
    expect(JSON.parse(sent[0]?.body ?? "")).toEqual(ADMIN)
    const cookies = await page.context().cookies()
    expect(sent[0]?.headers["x-xsrf-token"]).toBeTruthy()
    expect(cookies.map((cookie) => cookie.name)).toContain("postfly_session")
  })
})

setup.describe("an instance with its admin", () => {
  setup("says so", async ({ request }) => {
    const session = await (await request.get("/api/auth/session")).json()

    expect(session).toEqual({ setupRequired: false, user: null })
  })

  setup("sends a visitor from the setup to the sign-in page", async ({ page }) => {
    await page.goto("/setup")

    await expect(page).toHaveURL(/\/login$/)
    await expect(authPage(page).heading).toHaveText("Log in to Postfly")
  })

  setup("sends the admin from the setup to the dashboard", async ({ page }) => {
    await signIn(page)

    await page.goto("/setup")

    await expect(page).toHaveURL(/\/dashboard$/)
    await expect(shell(page).heading).toHaveText("Dashboard")
  })
})
