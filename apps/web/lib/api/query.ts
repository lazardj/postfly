import { MutationCache, QueryCache, QueryClient } from "@tanstack/react-query"
import createQueryApi from "openapi-react-query"

import { api } from "./client"
import { apiProblem, isSignedOut } from "./errors"

/**
 * The API as queries and mutations of TanStack Query: `$api.useQuery("get", "/api/sources")`.
 * It goes through the client of the web app, so it has the types of the OpenAPI document and
 * sends the CSRF token.
 */
export const $api = createQueryApi(api)

/** The key of the question who is signed in. */
export const SESSION_KEY = $api.queryOptions("get", "/api/auth/session").queryKey

/** How long what changes by itself, such as the list of events, stays on the screen: 5 s. */
export const REFRESH_INTERVAL = 5_000

/** How often a question that got no answer is asked again. */
const RETRIES = 2

/**
 * Whether a question that failed is asked again. One that the API refused is not: it would be
 * refused again. One that got no answer is, a few times: the network may be back.
 */
export function asksAgain(failures: number, error: unknown): boolean {
  return apiProblem(error) === undefined && failures < RETRIES
}

/**
 * Whether a question is asked again when the window gets the focus back. One that the API
 * refused is not, for the same reason.
 */
export function asksOnFocus(query: { state: { error: unknown } }): boolean {
  return apiProblem(query.state.error) === undefined
}

/**
 * The cache of what the API answered, one for the whole app.
 *
 * When any request is answered with "nobody is signed in", the question who is signed in is
 * asked again. The pages of the app go by its answer (`AppShell`), so a sign-in that ran out
 * leads to the sign-in page from wherever it is noticed.
 */
export function createQueryClient(): QueryClient {
  const onError = (error: unknown) => {
    if (isSignedOut(error)) {
      void client.invalidateQueries({ queryKey: SESSION_KEY })
    }
  }
  const client: QueryClient = new QueryClient({
    queryCache: new QueryCache({ onError }),
    mutationCache: new MutationCache({ onError }),
    defaultOptions: { queries: { retry: asksAgain, refetchOnWindowFocus: asksOnFocus } },
  })
  return client
}
