import type { Page } from "@playwright/test"

/** The parts of the page of an event, as a test finds them. */
export function eventPage(page: Page) {
  const main = page.getByRole("main")
  const part = (name: string) => main.getByRole("region", { name, exact: true })
  const deliveries = part("Deliveries")
  const delivery = (number: number) =>
    deliveries.getByRole("listitem", { name: `Delivery ${number}`, exact: true })
  const headers = main.getByRole("table", { name: "Headers of the request" })
  const dialog = page.getByRole("dialog", { name: "Replay this event" })
  return {
    /** The id of the event, whole. */
    id: main.locator("h1 + p code"),
    copyId: main.getByRole("button", { name: /^Cop(y|ied) the id of the event$/ }),
    /** What the page says about the request under a name, such as "Source". */
    fact: (name: string) =>
      main
        .locator("dl > div")
        .filter({ has: page.locator("dt", { hasText: new RegExp(`^${name}$`) }) })
        .locator("dd"),
    deliveries,
    /** The deliveries, by their numbers: 1 is the oldest. */
    all: deliveries.locator("ol > li[aria-label^='Delivery ']"),
    delivery,
    state: (number: number) => delivery(number).locator('[data-slot="badge"]'),
    attempts: (number: number) =>
      delivery(number)
        .getByRole("list", { name: `Attempts of delivery ${number}` })
        .getByRole("listitem"),
    /** The answer of the destination to an attempt, which a click on its line opens. */
    answer: (number: number, attempt = 1) => ({
      opener: delivery(number)
        .locator("summary")
        .nth(attempt - 1),
      body: delivery(number).getByLabel(
        `Body of the answer to attempt ${attempt} of delivery ${number}`
      ),
      headers: delivery(number).getByRole("table", {
        name: `Headers of the answer to attempt ${attempt} of delivery ${number}`,
      }),
    }),
    retry: (number: number) =>
      delivery(number).getByRole("button", { name: `Retry delivery #${number}` }),
    body: part("Body"),
    pretty: main.getByLabel("The body, laid out for reading"),
    raw: main.getByLabel("The body as it was sent"),
    look: (name: "Pretty" | "Raw") => main.getByRole("tab", { name }),
    copyBody: main.getByRole("button", { name: /^Cop(y|ied) the body$/ }),
    download: main.getByRole("link", { name: "Download" }),
    headers,
    /** The value of a header of the request, by its name. */
    header: (name: string) =>
      headers
        .locator("tbody tr")
        .filter({ has: page.locator("td:first-child", { hasText: new RegExp(`^${name}$`, "i") }) })
        .locator("td")
        .nth(1),
    /** The button of the page that asks for a replay, and the question that it opens. */
    replay: main.getByRole("button", { name: "Replay" }),
    dialog,
    connection: (name: string | RegExp) => dialog.getByRole("checkbox", { name }),
    confirm: dialog.getByRole("button", { name: "Replay" }),
    cancel: dialog.getByRole("button", { name: "Cancel" }),
    refused: dialog.getByRole("alert"),
    loading: page.getByRole("status", { name: "Loading the event" }),
    problem: main.getByRole("alert"),
    stale: main.getByRole("status").filter({ hasText: "Not up to date" }),
    toast: page.locator("[data-sonner-toast]"),
  }
}

/** The requests for an event that a page sends from now on: one entry for each. */
export function eventRequests(page: Page, eventId: string) {
  const asked: string[] = []
  page.on("request", (request) => {
    if (new URL(request.url()).pathname === `/api/events/${eventId}`) {
      asked.push(request.method())
    }
  })
  return asked
}
