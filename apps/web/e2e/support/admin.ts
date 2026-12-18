import { type APIRequestContext, expect, type Page } from "@playwright/test"

/** The admin of the Postfly that the tests run against. It is thrown away with its database. */
export const ADMIN = {
  email: "ada.admin@example.test",
  password: "e2e-password-Vt6qK9mW2xRd",
}

/** The initials that the app makes of the admin's email address. */
export const ADMIN_INITIALS = "AA"

/**
 * The header that a request which changes something needs: the CSRF token, which the API keeps
 * in a cookie. The token is read anew every time, because a sign-in replaces it.
 */
export async function csrf(request: APIRequestContext): Promise<Record<string, string>> {
  const token = async () =>
    (await request.storageState()).cookies.find((cookie) => cookie.name === "XSRF-TOKEN")?.value
  if ((await token()) === undefined) {
    // The answer to this question sets the cookie.
    await request.get("/api/auth/session")
  }
  const value = await token()
  expect(value, "the cookie with the CSRF token").toBeDefined()
  return { "X-XSRF-TOKEN": value as string }
}

/** Sends a request that changes something, with the CSRF token, and expects it to work. */
export async function send(
  request: APIRequestContext,
  method: "POST" | "PATCH" | "DELETE",
  url: string,
  data?: unknown
) {
  const response = await request.fetch(url, { method, headers: await csrf(request), data })
  expect(response.ok(), `${method} ${url} answered ${response.status()}`).toBe(true)
  return response
}

/**
 * Signs the browser of a test in as the admin, without the sign-in page: the request goes to
 * the API, and its cookies are those of the pages of the test.
 */
export async function signIn(page: Page) {
  await send(page.request, "POST", "/api/auth/login", ADMIN)
}
