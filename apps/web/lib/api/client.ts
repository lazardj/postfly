import createClient, { type ClientOptions, type Middleware } from "openapi-fetch"

import type { components, paths } from "./schema"

/** The one form of every error of the API, whatever its status. */
export type ApiError = components["schemas"]["ApiError"]

// The API keeps its CSRF token in this cookie, where the scripts of its own origin can read
// it, and takes a request that changes something only with the same value in this header.
const CSRF_COOKIE = "XSRF-TOKEN"
const CSRF_HEADER = "X-XSRF-TOKEN"

/** The methods that only read. The API asks no CSRF token of them. */
const READS = new Set(["GET", "HEAD", "OPTIONS"])

/**
 * The value of a cookie of this page, as the browser holds it. It is not decoded: the API
 * compares the header with the cookie as it came.
 */
function cookie(name: string): string | undefined {
  // No page, no cookies: while Next.js renders the static pages, for example.
  const cookies = typeof document === "undefined" ? "" : document.cookie
  for (const pair of cookies.split(";")) {
    const equals = pair.indexOf("=")
    if (equals >= 0 && pair.slice(0, equals).trim() === name) {
      return pair.slice(equals + 1).trim()
    }
  }
  return undefined
}

/**
 * Sends the CSRF token back with every request that changes something. The cookie is read when
 * the request is sent and its value is never kept, because a sign-in and a sign-out replace
 * the token.
 */
export const csrfToken: Middleware = {
  onRequest({ request }) {
    if (READS.has(request.method)) {
      return undefined
    }
    const token = cookie(CSRF_COOKIE)
    if (token) {
      request.headers.set(CSRF_HEADER, token)
    }
    return request
  },
}

/**
 * A client of the Postfly API. Its paths, parameters, bodies and answers have the types of the
 * API's OpenAPI document: `schema.d.ts` is generated from `openapi.json`, with
 * `pnpm --filter web generate:api`.
 *
 * @param options for a test: another address, another `fetch`
 */
export function createApi(options: ClientOptions = {}) {
  const client = createClient<paths>(options)
  client.use(csrfToken)
  return client
}

/**
 * The client of the web app. The API is at the origin that the app came from: Spring Boot
 * serves both, and in development `next dev` passes `/api` on to it.
 */
export const api = createApi()
