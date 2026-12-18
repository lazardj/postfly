import { createHmac } from "node:crypto"

import { type APIRequestContext, expect, type Page } from "@playwright/test"

import type { Received } from "./data"

/** A destination as the API shows it. */
export interface DestinationView {
  id: string
  name: string
  url: string
  headerNames: string[] | null
  signingSecretSet: boolean
  signingSecretHint: string | null
  timeoutMs: number
  maxConcurrency: number
  paused: boolean
}

/** A destination as the API has it now. */
export const destinationOf = async (request: APIRequestContext, id: string) =>
  (await (await request.get(`/api/destinations/${id}`)).json()) as DestinationView

/** The destinations as the API has them now. */
export const allDestinations = async (request: APIRequestContext) =>
  ((await (await request.get("/api/destinations")).json()) as { items: DestinationView[] }).items

/** What a test request carries, as the guide to the deliveries says. */
export const TEST_BODY = {
  type: "postfly.test",
  message: "A test request from Postfly. It carries no event.",
}

/**
 * Expects a request to be signed with a secret, as the guide to the deliveries says a
 * destination checks it: `Postfly-Signature: t=<unix time>,v1=<HMAC-SHA256 of "t.body">`.
 */
export function expectSignedWith(request: Received, secret: string) {
  const signature = String(request.headers["postfly-signature"])
  const parts = /^t=(\d+),v1=([0-9a-f]{64})$/.exec(signature)
  expect(parts, `the signature ${signature}`).not.toBeNull()
  const [, time, mac] = parts ?? []
  const expected = createHmac("sha256", secret).update(`${time}.${request.body}`).digest("hex")
  expect(mac).toBe(expected)
  // Made just now, and not long ago.
  expect(Math.abs(Date.now() / 1000 - Number(time))).toBeLessThan(300)
}

/** The parts of the pages of the destinations, as a test finds them. */
export function destinationPages(page: Page) {
  const main = page.getByRole("main")
  const table = main.getByRole("table", { name: "Destinations" })
  const part = (name: string) => main.getByRole("region", { name, exact: true })
  const field = (label: string) =>
    main.locator('[data-slot="field"]').filter({
      has: page.locator(`label:text-is("${label}")`),
    })
  const headers = main.locator('[data-slot="field-set"]')
  const headerList = main.getByRole("list", { name: "The headers of the destination" })
  const testing = part("Send a test request")
  const outcome = main.getByRole("region", { name: "What came of the test request" })
  const deleteDialog = page.getByRole("alertdialog")
  return {
    /** The list. */
    table,
    names: table.locator("tbody tr td:first-child"),
    row: (name: string) =>
      table.locator("tbody tr").filter({ has: page.getByRole("link", { name, exact: true }) }),
    cell: (name: string, column: number) =>
      table
        .locator("tbody tr")
        .filter({ has: page.getByRole("link", { name, exact: true }) })
        .locator("td")
        .nth(column),
    newDestination: main.getByRole("link", { name: "New destination" }),
    nothing: main.locator('[data-slot="empty"]'),
    loadingList: main.getByRole("status", { name: "Loading destinations" }),

    /** The fields of the form, of a new destination and of one that there is. */
    name: main.getByLabel("Name", { exact: true }),
    url: main.getByLabel("URL", { exact: true }),
    /** The headers, with what the page says about them and what the API said. */
    headers,
    headerList,
    /** A header that the destination has, by its name. */
    known: (name: string) => headerList.getByRole("listitem", { name, exact: true }),
    newValueOf: (name: string) => main.getByLabel(`New value of ${name}`, { exact: true }),
    removeHeader: (name: string) =>
      main.getByRole("button", { name: `Remove ${name}`, exact: true }),
    keepHeader: (name: string) => main.getByRole("button", { name: `Keep ${name}`, exact: true }),
    addHeader: main.getByRole("button", { name: "Add a header" }),
    /** A header that the form adds, counted from 1. */
    added: (n: number) =>
      headerList.getByRole("listitem", { name: `New header ${n}`, exact: true }),
    addedName: (n: number) => main.getByLabel(`Name of header ${n}`, { exact: true }),
    addedValue: (n: number) => main.getByLabel(`Value of header ${n}`, { exact: true }),
    leaveOut: (n: number) => main.getByRole("button", { name: `Leave out header ${n}` }),
    takeAllAway: main.getByRole("button", { name: "Take them all away" }),
    keepThem: main.getByRole("button", { name: "Keep them" }),
    secret: main.getByLabel("Signing secret", { exact: true }),
    stopSigning: main.getByRole("button", { name: "Stop signing" }),
    keepSigning: main.getByRole("button", { name: "Keep signing" }),
    timeout: main.getByLabel("Timeout in milliseconds"),
    concurrency: main.getByLabel("Deliveries at once"),
    startPaused: main.getByRole("switch", { name: "Start paused" }),
    /** One field with its label, what the page says about it and what the API said. */
    field,
    /** Everything that the API, or the form, said about the last request. */
    refusals: main.locator("form").getByRole("alert"),
    create: main.getByRole("button", { name: "Create destination" }),
    cancel: main.getByRole("link", { name: "Cancel" }),
    save: main.getByRole("button", { name: "Save changes" }),
    discard: main.getByRole("button", { name: "Discard changes" }),

    /** The page of one destination. */
    status: main.locator("h1 + p"),
    badge: main.locator("h1 + p").locator('[data-slot="badge"]'),
    address: main.locator("h1 + p").locator("code"),
    pause: main.getByRole("button", { name: "Pause", exact: true }),
    resume: main.getByRole("button", { name: "Resume", exact: true }),
    warning: main.getByText("The destination is paused:"),
    testing,
    sendTest: testing.getByRole("button", { name: "Send a test request" }),
    outcome,
    answer: outcome.getByLabel("The start of the answer"),
    settings: part("Settings"),
    remove: main.getByRole("button", { name: "Delete destination" }),
    deleteDialog,
    confirmDelete: deleteDialog.getByRole("button", { name: "Delete destination" }),
    loading: page.getByRole("status", { name: "Loading the destination" }),
    problem: main.getByRole("alert"),
    toast: page.locator("[data-sonner-toast]"),
  }
}
