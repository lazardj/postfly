import { expect, type Page } from "@playwright/test"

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

/** The bodies of the requests of a kind that a page sends to a URL from now on, as JSON. */
export function bodiesTo(page: Page, path: string, method: string) {
  const sent = requestsTo(page, path)
  return () =>
    sent
      .filter((request) => request.method === method)
      .map((request) => JSON.parse(request.body ?? "null") as Record<string, unknown>)
}

/** What the API says when it refuses a request. */
export interface Refusal {
  code: string
  message: string
  details: { field?: string }
}

/**
 * What the API says about the next request of a kind that the page sends to it, which the
 * test expects the API to refuse.
 */
export async function refusalOf(
  page: Page,
  method: string,
  act: () => Promise<void>
): Promise<Refusal> {
  const answered = page.waitForResponse(
    (response) =>
      response.request().method() === method && new URL(response.url()).pathname.startsWith("/api/")
  )
  await act()
  const response = await answered
  expect(response.ok(), "the API refuses the request").toBe(false)
  return ((await response.json()) as { error: Refusal }).error
}

/** Answers the requests of a kind to a URL in the place of the API, with a refusal. */
export const refuse = (page: Page, url: string, method: string, message: string, field?: string) =>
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
