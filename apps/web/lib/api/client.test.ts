import { afterEach, describe, expect, test, vi } from "vitest"

import { type ApiError, createApi, csrfToken } from "./client"

const ORIGIN = "http://postfly.test"
const ID = "0193a6b2-7c1e-7000-8000-000000000001"
const TOKEN = "0f8fad5b-d9cb-469f-a165-70867728950e"
const CSRF_HEADER = "X-XSRF-TOKEN"

/** A client whose requests go nowhere: they are kept, and answered with what the test says. */
function recording(answer: () => Response = () => Response.json({ items: [] })) {
  const sent: Request[] = []
  const api = createApi({
    baseUrl: ORIGIN,
    fetch: async (request) => {
      sent.push(request)
      return answer()
    },
  })
  return { api, sent }
}

/** The cookies of the page, as `document.cookie` gives them. */
function browserHas(cookies: string) {
  vi.stubGlobal("document", { cookie: cookies })
}

/** What the middleware makes of a request with this method. */
async function sentWith(method: string) {
  const request = new Request(`${ORIGIN}/api/sources`, { method })
  const made = await csrfToken.onRequest!({
    request,
    schemaPath: "/api/sources",
    params: {},
    id: "a-request",
    options: { baseUrl: ORIGIN } as never,
  })
  return made instanceof Request ? made : request
}

afterEach(() => {
  vi.unstubAllGlobals()
})

describe("the CSRF token", () => {
  test.each(["POST", "PUT", "PATCH", "DELETE"])("goes along with %s", async (method) => {
    browserHas(`XSRF-TOKEN=${TOKEN}`)

    expect((await sentWith(method)).headers.get(CSRF_HEADER)).toBe(TOKEN)
  })

  test.each(["GET", "HEAD", "OPTIONS"])("stays out of %s, which only reads", async (method) => {
    browserHas(`XSRF-TOKEN=${TOKEN}`)

    expect((await sentWith(method)).headers.has(CSRF_HEADER)).toBe(false)
  })

  test("goes along with every kind of change that the API has", async () => {
    browserHas(`XSRF-TOKEN=${TOKEN}`)
    const { api, sent } = recording()

    await api.POST("/api/sources", { body: { name: "Orders", verifier: "none" } })
    await api.PATCH("/api/sources/{id}", { params: { path: { id: ID } }, body: { name: "Shop" } })
    await api.DELETE("/api/sources/{id}", { params: { path: { id: ID } } })
    await api.POST("/api/auth/logout")

    expect(sent.map((request) => request.method)).toEqual(["POST", "PATCH", "DELETE", "POST"])
    for (const request of sent) {
      expect(request.headers.get(CSRF_HEADER)).toBe(TOKEN)
    }
  })

  test("stays out of a request of the client that only reads", async () => {
    browserHas(`XSRF-TOKEN=${TOKEN}`)
    const { api, sent } = recording()

    await api.GET("/api/sources")

    expect(sent).toHaveLength(1)
    expect(sent[0]!.headers.has(CSRF_HEADER)).toBe(false)
  })

  test("is found among the other cookies of the page", async () => {
    browserHas(`theme=dark; XSRF-TOKEN=${TOKEN}; sidebar=open`)

    expect((await sentWith("POST")).headers.get(CSRF_HEADER)).toBe(TOKEN)
  })

  test("is the one that the cookie has when the request is sent", async () => {
    const { api, sent } = recording()

    // A sign-in gives the browser a new token.
    browserHas("XSRF-TOKEN=the-first")
    await api.POST("/api/auth/login", { body: { email: "ana@example.test", password: "p" } })
    browserHas("XSRF-TOKEN=the-second")
    await api.POST("/api/auth/logout")

    expect(sent.map((request) => request.headers.get(CSRF_HEADER))).toEqual([
      "the-first",
      "the-second",
    ])
  })

  test("is sent as the cookie has it, not decoded and not cut short", async () => {
    browserHas("XSRF-TOKEN=a%3Db=c%20d")

    expect((await sentWith("POST")).headers.get(CSRF_HEADER)).toBe("a%3Db=c%20d")
  })

  test.each([
    ["no cookie at all", ""],
    ["only other cookies", "theme=dark; sidebar=open"],
    ["a cookie whose name ends like it", `NOT-XSRF-TOKEN=${TOKEN}`],
    ["a cookie whose name begins like it", `XSRF-TOKEN-OLD=${TOKEN}`],
    ["the name in other letters", `xsrf-token=${TOKEN}`],
    ["the cookie without a value", "XSRF-TOKEN="],
    ["the name alone", "XSRF-TOKEN"],
    // A cookie can be a value without a name. This one is the name and one more letter.
    ["a value without a name that begins like it", "XSRF-TOKENx"],
  ])("is not made up when the page has %s", async (_, cookies) => {
    browserHas(cookies)
    const { api, sent } = recording()

    await api.POST("/api/auth/logout")

    // The request is sent all the same. The API refuses it and says why.
    expect(sent).toHaveLength(1)
    expect(sent[0]!.headers.has(CSRF_HEADER)).toBe(false)
  })

  test("is not looked for where there is no page", async () => {
    // As while Next.js renders the static pages: there is no document.
    expect(typeof document).toBe("undefined")

    expect((await sentWith("POST")).headers.has(CSRF_HEADER)).toBe(false)
  })
})

describe("a request", () => {
  test("goes to the path of the API with its body as JSON", async () => {
    const { api, sent } = recording()

    await api.POST("/api/sources", { body: { name: "Orders", verifier: "none", slug: null } })

    expect(sent[0]!.url).toBe(`${ORIGIN}/api/sources`)
    expect(sent[0]!.headers.get("Content-Type")).toBe("application/json")
    expect(await sent[0]!.json()).toEqual({ name: "Orders", verifier: "none", slug: null })
  })

  test("has its id in the path and what narrows a list in the query", async () => {
    const { api, sent } = recording()

    await api.GET("/api/sources/{id}", { params: { path: { id: ID } } })
    await api.GET("/api/events", { params: { query: { source: ID, state: "FAILED", limit: 20 } } })

    expect(sent[0]!.url).toBe(`${ORIGIN}/api/sources/${ID}`)
    expect(sent[1]!.url).toBe(`${ORIGIN}/api/events?source=${ID}&state=FAILED&limit=20`)
  })

  test("names no origin, so that a browser sends it to the origin of its page", async () => {
    // The client of the app is made like this one, with no address of its own. A browser reads
    // the path against the address of the page, where Spring Boot serves the API as well.
    const asked: string[] = []
    const sent: Request[] = []
    const api = createApi({
      Request: class extends Request {
        constructor(input: RequestInfo | URL, init?: RequestInit) {
          asked.push(String(input))
          super(new URL(String(input), "https://hooks.example.test/events/view?id=1"), init)
        }
      },
      fetch: async (request) => {
        sent.push(request)
        return Response.json({})
      },
    })

    await api.GET("/api/stats")

    expect(asked).toEqual(["/api/stats"])
    expect(sent[0]!.url).toBe("https://hooks.example.test/api/stats")
  })
})

describe("an answer", () => {
  test("of a success is the data", async () => {
    const { api } = recording(() => Response.json({ items: [], nextCursor: null }))

    const { data, error, response } = await api.GET("/api/events")

    expect(response.status).toBe(200)
    expect(data).toEqual({ items: [], nextCursor: null })
    expect(error).toBeUndefined()
  })

  test("of a refusal is the error in the one form of the API", async () => {
    const refusal: ApiError = {
      error: {
        code: "invalid_input",
        message: "Give the source a name.",
        details: { field: "name" },
      },
    }
    const { api } = recording(() => Response.json(refusal, { status: 400 }))

    const { data, error, response } = await api.POST("/api/sources", {
      body: { name: "", verifier: "none" },
    })

    expect(response.status).toBe(400)
    expect(data).toBeUndefined()
    expect(error?.error.code).toBe("invalid_input")
    expect(error?.error.details).toEqual({ field: "name" })
  })

  test("without a body is no data and no error", async () => {
    const { api } = recording(() => new Response(null, { status: 204 }))

    const { data, error, response } = await api.DELETE("/api/sources/{id}", {
      params: { path: { id: ID } },
    })

    expect(response.status).toBe(204)
    expect(data).toBeUndefined()
    expect(error).toBeUndefined()
  })
})

describe("the types of the client", () => {
  // `tsc` holds these, with `pnpm exec turbo run typecheck`: a line that is marked as an error
  // and compiles fails the check. Run as a test, they only show that nothing throws.
  //
  // The types do not catch a field that a body does not have, such as a misspelled one: for
  // TypeScript, an object with more fields still fits. The API refuses it and names the field.
  test("refuse what the OpenAPI document does not have", async () => {
    const { api } = recording()

    // @ts-expect-error The API has no such path.
    await api.GET("/api/nothing-here")
    // @ts-expect-error A new source needs its verifier.
    await api.POST("/api/sources", { body: { name: "Orders" } })
    // @ts-expect-error The name of a source is a text.
    await api.PATCH("/api/sources/{id}", { params: { path: { id: ID } }, body: { name: 5 } })
    // @ts-expect-error This is no state of a delivery.
    await api.GET("/api/events", { params: { query: { state: "failed" } } })
    // @ts-expect-error A source cannot be replaced, only changed.
    await api.PUT("/api/sources/{id}", { params: { path: { id: ID } } })

    const { data } = await api.GET("/api/sources")
    // @ts-expect-error The secret of a source is in no list.
    expect(data?.items[0]?.secret).toBeUndefined()
  })
})
