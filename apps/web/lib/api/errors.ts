import type { ApiError } from "./client"

/** What the API says about a request that it refused: a code, a message and details. */
export type ApiProblem = ApiError["error"]

/** What is shown when no answer of the API came back. */
export const UNREACHABLE = "Postfly could not be reached. Check your connection and try again."

/**
 * The error of the API in what a request failed with, or `undefined` if the API did not answer:
 * the network failed, or something between the browser and Postfly answered in its place.
 */
export function apiProblem(error: unknown): ApiProblem | undefined {
  if (typeof error !== "object" || error === null || !("error" in error)) {
    return undefined
  }
  const problem = error.error
  if (typeof problem !== "object" || problem === null) {
    return undefined
  }
  const { code, message } = problem as Record<string, unknown>
  return typeof code === "string" && typeof message === "string"
    ? (problem as ApiProblem)
    : undefined
}

/**
 * Whether the API answered that nobody is signed in. On a page of the app that means the
 * sign-in ran out, or was ended in another tab.
 */
export function isSignedOut(error: unknown): boolean {
  return apiProblem(error)?.code === "unauthenticated"
}

/** The words to show for a request that failed: those of the API, if it answered. */
export function messageOf(error: unknown): string {
  return apiProblem(error)?.message ?? UNREACHABLE
}

/**
 * The field of the request that the API refused, or `undefined` if it was not one field: the
 * API names it for a value that cannot be used (`details.field`).
 */
export function fieldOf(error: unknown): string | undefined {
  const field = apiProblem(error)?.details?.field
  return typeof field === "string" ? field : undefined
}
