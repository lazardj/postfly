import type { Page } from "@playwright/test"

/** The parts of the pages before the sign-in, as a test finds them. */
export function authPage(page: Page) {
  return {
    heading: page.getByRole("heading", { level: 1 }),
    logo: page.locator('img[src^="/brand/postfly-logo-"]:visible'),
    card: page.locator('[data-slot="card"]'),
    email: page.getByLabel("Email"),
    password: page.getByLabel("Password", { exact: true }),
    confirm: page.getByLabel("Confirm password"),
    login: page.getByRole("button", { name: "Login" }),
    create: page.getByRole("button", { name: "Create account" }),
    errors: page.locator('[data-slot="field-error"]'),
  }
}

/** The requests that a page sends to a URL of the API from now on, in the order they went. */
export function requestsTo(page: Page, path: string) {
  const sent: { method: string; headers: Record<string, string>; body: string | null }[] = []
  page.on("request", (request) => {
    if (new URL(request.url()).pathname === path) {
      sent.push({
        method: request.method(),
        headers: request.headers(),
        body: request.postData(),
      })
    }
  })
  return sent
}

/** Holds the answers to a URL back until the test lets them go. */
export async function holdBack(page: Page, url: string) {
  let letGo = () => {}
  const held = new Promise<void>((resolve) => (letGo = resolve))
  await page.route(url, async (route) => {
    await held
    await route.continue()
  })
  return letGo
}
