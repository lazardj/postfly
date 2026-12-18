import { createHmac, randomUUID } from "node:crypto"
import { createServer, type IncomingHttpHeaders, type Server, type ServerResponse } from "node:http"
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

/** A request that the destination of the tests got, whole. Its header names are lower case. */
export interface Received {
  headers: IncomingHttpHeaders
  body: string
}

type Path = "/ok" | "/fail" | "/hold"

/**
 * A destination on this machine, for Postfly to deliver to. It answers by the path that it is
 * asked at: `/ok` with 200, `/fail` with 500, and `/hold` not at all until it is closed.
 *
 * @param port the port to listen at, to start a destination again where it was. Any free one
 *     by default.
 */
export async function startDestination(port = 0) {
  const held: ServerResponse[] = []
  const asked: string[] = []
  const received: (Received & { path: string })[] = []
  const server: Server = createServer((request, response) => {
    asked.push(request.url ?? "")
    const chunks: Buffer[] = []
    request.on("data", (chunk: Buffer) => chunks.push(chunk))
    request.on("end", () => {
      const body = Buffer.concat(chunks).toString("utf8")
      received.push({ path: request.url ?? "", headers: request.headers, body })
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
  })
  await new Promise<void>((resolve) => server.listen(port, "127.0.0.1", resolve))
  const at = (server.address() as AddressInfo).port
  return {
    /** The port that it listens at. */
    port: at,
    url: (path: Path) => `http://127.0.0.1:${at}${path}`,
    /** How many requests it got at a path. */
    asked: (path: Path) => asked.filter((url) => url === path).length,
    /** The requests that it got at a path, with their headers and bodies, once they were read. */
    received: (path: Path): Received[] => received.filter((request) => request.path === path),
    close: () =>
      new Promise<void>((resolve) => {
        held.forEach((response) => response.destroy())
        server.closeAllConnections()
        server.close(() => resolve())
      }),
  }
}
