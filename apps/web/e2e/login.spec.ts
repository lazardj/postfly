import { expect, type Page, test } from "@playwright/test"

import { ADMIN, signIn } from "./support/admin"
import { authPage, holdBack, requestsTo } from "./support/auth"
import { atRest, shell } from "./support/shell"

const LOGIN = "/api/auth/login"
const WRONG = "Email or password is incorrect."

/**
 * A sign-in that fails counts: after 10 from one address Postfly refuses that address for a
 * while, and every test comes from this one. So only the tests that say so fail a sign-in for
 * real. The others give the page an answer of their own.
 */
async function signInWith(page: Page, email: string, password: string) {
  const form = authPage(page)
  await form.email.fill(email)
  await form.password.fill(password)
  await form.login.click()
}

test.describe("the sign-in page", () => {
  test("has the logo, two fields and a button", async ({ page }) => {
    await page.goto("/login")
    const { heading, logo, card, email, password, login, errors } = authPage(page)

    await expect(page).toHaveTitle("Login · Postfly")
    await expect(heading).toHaveText("Log in to Postfly")
    await expect(logo).toHaveCount(1)
    const top = async (locator: typeof logo) => (await locator.boundingBox())?.y ?? 0
    expect(await top(logo)).toBeLessThan(await top(card))
    await expect(card.locator("input")).toHaveCount(2)
    await expect(email).toHaveAttribute("type", "email")
    await expect(password).toHaveAttribute("type", "password")
    await expect(email).toHaveAttribute("autocomplete", "username")
    await expect(password).toHaveAttribute("autocomplete", "current-password")
    await expect(login).toBeEnabled()
    await expect(errors).toHaveCount(0)
    await expect(shell(page).sidebar).toHaveCount(0)
  })

  test("has nothing that Postfly does not have", async ({ page }) => {
    await page.goto("/login")
    await expect(authPage(page).login).toBeVisible()

    // One button, and no link to an account with somebody else, to a new one or to a reset.
    await expect(page.getByRole("button")).toHaveText(["Login"])
    await expect(page.getByRole("link")).toHaveCount(0)
    for (const words of ["Google", "Sign up", "Forgot"]) {
      await expect(page.getByText(words)).toHaveCount(0)
    }
  })

  test("shows the logo for the theme", async ({ page }) => {
    await page.emulateMedia({ colorScheme: "light" })
    await page.goto("/login")
    await expect(authPage(page).logo).toHaveAttribute("src", "/brand/postfly-logo-light.svg")

    await page.emulateMedia({ colorScheme: "dark" })
    await expect(authPage(page).logo).toHaveAttribute("src", "/brand/postfly-logo-dark.svg")
  })
})

test.describe("a sign-in", () => {
  test("leads back to the page that the visitor was sent away from", async ({ page }) => {
    await page.goto("/sources")
    await expect(page).toHaveURL(/\/login\?next=\/sources$/)

    await signInWith(page, ADMIN.email, ADMIN.password)

    await expect(page).toHaveURL(/\/sources$/)
    await expect(shell(page).heading).toHaveText("Sources")
    await expect(shell(page).userButton).toContainText(ADMIN.email)
  })

  test("leads back to the events from the events", async ({ page }) => {
    await page.goto("/events")
    await expect(page).toHaveURL(/\/login\?next=\/events$/)

    await signInWith(page, ADMIN.email, ADMIN.password)

    await expect(page).toHaveURL(/\/events$/)
    await expect(shell(page).heading).toHaveText("Events")
  })

  test("leads back to the query string and the fragment of the page", async ({ page }) => {
    await page.goto("/settings?tab=keys#api-keys")
    await expect(page).toHaveURL(/\/login\?next=/)

    await signInWith(page, ADMIN.email, ADMIN.password)

    await expect(page).toHaveURL(/\/settings\?tab=keys#api-keys$/)
    await expect(shell(page).heading).toHaveText("Settings")
  })

  test("leads to the dashboard if nothing says where", async ({ page }) => {
    await page.goto("/login")

    await signInWith(page, ADMIN.email, ADMIN.password)

    await expect(page).toHaveURL(/\/dashboard$/)
    await expect(shell(page).heading).toHaveText("Dashboard")
  })

  for (const next of [
    "https://evil.test",
    "https://evil.test/events",
    "//evil.test",
    "/\\evil.test",
    "/.//evil.test",
    "javascript:alert(1)",
    "/api/auth/session",
    "/login",
  ]) {
    test(`leads to the dashboard and nowhere else for next=${next}`, async ({ page, baseURL }) => {
      const elsewhere: string[] = []
      page.on("request", (request) => {
        if (new URL(request.url()).origin !== baseURL) {
          elsewhere.push(request.url())
        }
      })
      await page.goto(`/login?next=${encodeURIComponent(next)}`)

      await signInWith(page, ADMIN.email, ADMIN.password)

      await expect(page).toHaveURL(/\/dashboard$/)
      await expect(shell(page).heading).toHaveText("Dashboard")
      expect(elsewhere).toEqual([])
    })
  }

  test("works with the Enter key", async ({ page }) => {
    await page.goto("/login")
    const { email, password } = authPage(page)

    await email.fill(ADMIN.email)
    await password.fill(ADMIN.password)
    await password.press("Enter")

    await expect(page).toHaveURL(/\/dashboard$/)
  })

  test("takes the email address in any case", async ({ page }) => {
    await page.goto("/login")

    await signInWith(page, ADMIN.email.toUpperCase(), ADMIN.password)

    await expect(page).toHaveURL(/\/dashboard$/)
  })

  test("sends one request, with the CSRF token, and no second one meanwhile", async ({ page }) => {
    await page.goto("/login")
    const sent = requestsTo(page, LOGIN)
    const letGo = await holdBack(page, `**${LOGIN}`)
    const { login } = authPage(page)

    await signInWith(page, ADMIN.email, ADMIN.password)

    await expect(login).toBeDisabled()
    await login.click({ force: true })
    await page.keyboard.press("Enter")
    letGo()

    await expect(page).toHaveURL(/\/dashboard$/)
    expect(sent).toHaveLength(1)
    expect(sent[0]?.method).toBe("POST")
    expect(JSON.parse(sent[0]?.body ?? "")).toEqual(ADMIN)
    expect(sent[0]?.headers["x-xsrf-token"]).toBeTruthy()
  })

  test("keeps its button off until the next page is there", async ({ page }) => {
    // Playwright does not look at a page that is on its way to another one, so the page says
    // itself whenever its button goes off or on.
    const off: boolean[] = []
    await page.exposeFunction("buttonIsOff", (state: boolean) => void off.push(state))
    await page.goto("/login")
    const sent = requestsTo(page, LOGIN)
    const { login } = authPage(page)
    await expect(login).toBeEnabled()
    await login.evaluate((button: HTMLButtonElement) => {
      const say = (window as unknown as { buttonIsOff: (state: boolean) => void }).buttonIsOff
      new MutationObserver(() => say(button.disabled)).observe(button, {
        attributes: true,
        attributeFilter: ["disabled"],
      })
    })
    // The sign-in has its answer at once, and the page that it leads to is slow.
    await page.route("**/dashboard", async (route) => {
      await new Promise((resolve) => setTimeout(resolve, 500))
      await route.continue()
    })

    await signInWith(page, ADMIN.email, ADMIN.password)

    await expect(page).toHaveURL(/\/dashboard$/)
    await expect(shell(page).heading).toHaveText("Dashboard")
    // Off when it was pressed, and never on again.
    expect(off).toEqual([true])
    expect(sent).toHaveLength(1)
  })
})

test.describe("a sign-in that fails", () => {
  // The two sign-ins of the whole run that Postfly counts as failed.
  test("says the same for a wrong password and for an address that nobody has", async ({
    page,
  }) => {
    await page.goto("/login?next=/sources")
    const { email, password, login, errors } = authPage(page)

    await signInWith(page, ADMIN.email, "not-the-password-of-the-admin")

    await expect(errors).toHaveText([WRONG])
    await expect(errors).toHaveAttribute("role", "alert")
    await expect(page).toHaveURL(/\/login\?next=\/sources$/)
    await expect(login).toBeEnabled()
    // What was typed is still there, and the next key replaces the password.
    await expect(email).toHaveValue(ADMIN.email)
    await expect(password).toBeFocused()
    expect((await page.request.get("/api/auth/session").then((r) => r.json())).user).toBe(null)

    await signInWith(page, "nobody@example.test", ADMIN.password)

    await expect(errors).toHaveText([WRONG])

    // The right ones work after that, and lead to where the visitor was going.
    await signInWith(page, ADMIN.email, ADMIN.password)

    await expect(page).toHaveURL(/\/sources$/)
  })

  test("shows no error while the next try is on its way", async ({ page }) => {
    await page.route(`**${LOGIN}`, (route) =>
      route.fulfill({
        status: 401,
        json: { error: { code: "invalid_credentials", message: WRONG, details: {} } },
      })
    )
    await page.goto("/login")
    const { errors, login } = authPage(page)
    await signInWith(page, ADMIN.email, "wrong")
    await expect(errors).toHaveText([WRONG])

    await page.unroute(`**${LOGIN}`)
    const letGo = await holdBack(page, `**${LOGIN}`)
    await signInWith(page, ADMIN.email, ADMIN.password)

    await expect(login).toBeDisabled()
    await expect(errors).toHaveCount(0)
    letGo()
    await expect(page).toHaveURL(/\/dashboard$/)
  })

  test("shows what the API says after too many of them", async ({ page }) => {
    const words = "Too many sign-ins have failed. Try again in 12 minutes."
    await page.route(`**${LOGIN}`, (route) =>
      route.fulfill({
        status: 429,
        headers: { "Retry-After": "720" },
        json: {
          error: {
            code: "too_many_sign_in_attempts",
            message: words,
            details: { retryAfterSeconds: 720 },
          },
        },
      })
    )
    await page.goto("/login")

    await signInWith(page, ADMIN.email, ADMIN.password)

    await expect(authPage(page).errors).toHaveText([words])
    await expect(authPage(page).login).toBeEnabled()
    await expect(page).toHaveURL(/\/login$/)
  })

  test("says when Postfly could not be reached, and never why", async ({ page }) => {
    await page.goto("/login")
    await page.route(`**${LOGIN}`, (route) => route.abort("connectionrefused"))

    await signInWith(page, ADMIN.email, ADMIN.password)

    await expect(authPage(page).errors).toHaveText([
      "Postfly could not be reached. Check your connection and try again.",
    ])
    await expect(authPage(page).login).toBeEnabled()
  })
})

test.describe("the sign-in page without an answer to who is signed in", () => {
  test("says so in the place of the form, and can try again", async ({ page }) => {
    await page.route("**/api/auth/session", (route) => route.abort())
    await page.goto("/login")
    const { login, heading } = authPage(page)

    const alert = page.getByRole("alert").filter({ hasText: "Postfly could not be reached." })
    await expect(alert).toBeVisible({ timeout: 15_000 })
    await expect(login).toHaveCount(0)
    await expect(heading).toHaveText("Log in to Postfly")

    await page.unroute("**/api/auth/session")
    await alert.getByRole("button", { name: "Try again" }).click()

    await expect(login).toBeEnabled()
    await expect(alert).toHaveCount(0)
  })

  test("keeps its button off until the answer is there", async ({ page }) => {
    const letGo = await holdBack(page, "**/api/auth/session")
    await page.goto("/login")
    const { login, email } = authPage(page)

    await expect(email).toBeVisible()
    await expect(login).toBeDisabled()

    letGo()
    await expect(login).toBeEnabled()
  })
})

test.describe("the admin who is signed in already", () => {
  test.beforeEach(async ({ page }) => {
    await signIn(page)
  })

  test("is sent on from the sign-in page to the dashboard", async ({ page }) => {
    await page.goto("/login")

    await expect(page).toHaveURL(/\/dashboard$/)
    await expect(shell(page).heading).toHaveText("Dashboard")
  })

  test("is sent on to where the address says", async ({ page }) => {
    await page.goto("/login?next=/sources")

    await expect(page).toHaveURL(/\/sources$/)
    await expect(shell(page).heading).toHaveText("Sources")
  })

  test("is sent on to nowhere else", async ({ page }) => {
    await page.goto(`/login?next=${encodeURIComponent("https://evil.test/events")}`)

    await expect(page).toHaveURL(/127\.0\.0\.1:\d+\/dashboard$/)
    await expect(shell(page).heading).toHaveText("Dashboard")
  })

  test("finds the sign-in page after signing out, and can sign in again", async ({ page }) => {
    await page.goto("/sources")
    await shell(page).userButton.click()
    await atRest(shell(page).menu)
    await shell(page).menu.getByRole("menuitem", { name: "Log out" }).click()

    await expect(page).toHaveURL(/\/login$/)
    await expect(authPage(page).heading).toHaveText("Log in to Postfly")

    await signInWith(page, ADMIN.email, ADMIN.password)

    await expect(page).toHaveURL(/\/dashboard$/)
    await expect(shell(page).userButton).toContainText(ADMIN.email)
  })
})
