import { describe, expect, test } from "vitest"

import { asksAgain, asksOnFocus, createQueryClient, SESSION_KEY } from "./query"

const refused = (code: string) => ({ error: { code, message: "No.", details: {} } })
const SESSION = { setupRequired: false, user: { id: "an-id", email: "admin@example.test" } }

/** A cache that knows who is signed in, and a question that fails with this error. */
async function afterFailing(error: unknown) {
  const client = createQueryClient()
  client.setQueryData(SESSION_KEY, SESSION)
  await client
    .fetchQuery({
      queryKey: ["get", "/api/sources"],
      queryFn: () => Promise.reject(error),
      retry: false,
    })
    .catch(() => undefined)
  return client
}

describe("the key of the session", () => {
  test("is the request that asks who is signed in", () => {
    expect(SESSION_KEY).toEqual(["get", "/api/auth/session"])
  })
})

describe("a question that failed", () => {
  test("is not asked again when the API refused it", () => {
    expect(asksAgain(0, refused("not_found"))).toBe(false)
  })

  test("is asked again twice when it got no answer", () => {
    const noAnswer = new TypeError("Failed to fetch")

    expect([0, 1, 2, 3].map((failures) => asksAgain(failures, noAnswer))).toEqual([
      true,
      true,
      false,
      false,
    ])
  })

  test("is what a query of the cache goes by", () => {
    expect(createQueryClient().getDefaultOptions().queries?.retry).toBe(asksAgain)
  })

  test("is not asked again when the window gets the focus back, if the API refused it", () => {
    expect(asksOnFocus({ state: { error: refused("not_found") } })).toBe(false)
  })

  test("is asked again when the window gets the focus back, if it got no answer", () => {
    expect(asksOnFocus({ state: { error: new TypeError("Failed to fetch") } })).toBe(true)
  })

  test("that did not fail is asked again when the window gets the focus back", () => {
    expect(asksOnFocus({ state: { error: null } })).toBe(true)
    expect(createQueryClient().getDefaultOptions().queries?.refetchOnWindowFocus).toBe(asksOnFocus)
  })
})

describe("an answer that nobody is signed in", () => {
  test("to a query makes the session stale", async () => {
    const client = await afterFailing(refused("unauthenticated"))

    expect(client.getQueryState(SESSION_KEY)?.isInvalidated).toBe(true)
  })

  test("to a mutation makes the session stale", async () => {
    const client = createQueryClient()
    client.setQueryData(SESSION_KEY, SESSION)

    await client
      .getMutationCache()
      .build(client, { mutationFn: () => Promise.reject(refused("unauthenticated")) })
      .execute(undefined)
      .catch(() => undefined)

    expect(client.getQueryState(SESSION_KEY)?.isInvalidated).toBe(true)
  })

  test.each([
    ["another refusal", refused("not_found")],
    ["a wrong password", refused("invalid_credentials")],
    ["no answer", new TypeError("Failed to fetch")],
  ])("is not %s", async (_, error) => {
    const client = await afterFailing(error)

    expect(client.getQueryState(SESSION_KEY)?.isInvalidated).toBe(false)
  })

  test("keeps the other answers of the cache", async () => {
    const client = createQueryClient()
    client.setQueryData(SESSION_KEY, SESSION)
    client.setQueryData(["get", "/api/stats"], { failed: { total: 3 } })

    await client
      .fetchQuery({
        queryKey: ["get", "/api/sources"],
        queryFn: () => Promise.reject(refused("unauthenticated")),
        retry: false,
      })
      .catch(() => undefined)

    expect(client.getQueryState(["get", "/api/stats"])?.isInvalidated).toBe(false)
  })
})
