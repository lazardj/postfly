import { createHmac, randomUUID } from "node:crypto"
import { createServer, type Server, type ServerResponse } from "node:http"
import type { AddressInfo } from "node:net"

import { type APIRequestContext, expect } from "@playwright/test"

import { send } from "./admin"

/** A name that no other test and no earlier run has used. */
export const unique = (what: string) => `${what} ${randomUUID().slice(0, 8)}`

export interface Source {
  id: string
  slug: string
  name: string
}

/** Creates a source through the API. It checks no signature unless the test says otherwise. */
export async function createSource(
  request: APIRequestContext,
  more: Record<string, unknown> = {}
): Promise<Source> {
  const body = { name: unique("Source"), verifier: "none", ...more }
  return (await send(request, "POST", "/api/sources", body)).json()
}

/** Creates a destination through the API. */
export async function createDestination(
  request: APIRequestContext,
  url: string,
  more: Record<string, unknown> = {}
): Promise<{ id: string; name: string }> {
  const body = { name: unique("Destination"), url, ...more }
  return (await send(request, "POST", "/api/destinations", body)).json()
}

/** Connects a source to a destination through the API. */
export async function createConnection(
  request: APIRequestContext,
  source: Source,
  destination: { id: string },
  more: Record<string, unknown> = {}
): Promise<{ id: string }> {
  const body = { sourceId: source.id, destinationId: destination.id, ...more }
  return (await send(request, "POST", "/api/connections", body)).json()
}

/**
 * Sends a webhook to a source, as a sender would, and expects Postfly to store it.
 *
 * @return the id of the event
 */
export async function sendWebhook(
  request: APIRequestContext,
  source: Source,
  body: string | Buffer = JSON.stringify({ sent: randomUUID() }),
  headers: Record<string, string> = {},
  query = ""
): Promise<string> {
  const response = await request.post(`/in/${source.slug}${query}`, {
    data: Buffer.from(body),
    headers: { "Content-Type": "application/json", ...headers },
  })
  expect(response.status(), `the webhook to ${source.slug}`).toBe(200)
  return ((await response.json()) as { id: string }).id
}

/** The signature that the `hmac` verifier expects for a body, as it is set up by itself. */
export const signatureOf = (secret: string, body: string) =>
  createHmac("sha256", secret).update(body).digest("hex")

/** The states of the deliveries of an event, as the API says them, sorted. */
export async function deliveryStates(request: APIRequestContext, eventId: string) {
  const event = (await (await request.get(`/api/events/${eventId}`)).json()) as {
    deliveries: { state: string }[]
  }
  return event.deliveries.map((delivery) => delivery.state).sort()
}

/** What the destination of the tests answers at `/ok`. */
export const OK_ANSWER = '{"received":true}'

/** What it answers at `/fail`. */
export const FAIL_ANSWER = "The destination is out of order."

/** The value of the cookie that it sets at `/ok`: a header that Postfly does not show. */
export const COOKIE_OF_THE_ANSWER = "visit=secret-of-the-destination"

/**
 * A destination on this machine, for Postfly to deliver to. It answers by the path that it is
 * asked at: `/ok` with 200, `/fail` with 500, and `/hold` not at all until it is closed.
 */
export async function startDestination() {
  const held: ServerResponse[] = []
  const asked: string[] = []
  const server: Server = createServer((request, response) => {
    request.resume()
    asked.push(request.url ?? "")
    if (request.url === "/hold") {
      held.push(response)
    } else if (request.url === "/ok") {
      response
        .writeHead(200, {
          "Content-Type": "application/json",
          "X-Handled-By": "the destination of the tests",
          "Set-Cookie": COOKIE_OF_THE_ANSWER,
        })
        .end(OK_ANSWER)
    } else {
      response.writeHead(500, { "Content-Type": "text/plain" }).end(FAIL_ANSWER)
    }
  })
  await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", resolve))
  const { port } = server.address() as AddressInfo
  return {
    url: (path: "/ok" | "/fail" | "/hold") => `http://127.0.0.1:${port}${path}`,
    /** How many requests it got at a path. */
    asked: (path: "/ok" | "/fail" | "/hold") => asked.filter((url) => url === path).length,
    close: () =>
      new Promise<void>((resolve) => {
        held.forEach((response) => response.destroy())
        server.closeAllConnections()
        server.close(() => resolve())
      }),
  }
}
