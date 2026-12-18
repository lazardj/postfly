import { type APIRequestContext, expect, type Page } from "@playwright/test"

import { comeBack } from "./browser"
import { createConnection, createDestination, createSource, sendWebhook } from "./data"

/** What the API counts of the deliveries that failed at one destination. */
export interface AtDestination {
  destinationId: string
  count: number
  firstFailedAt: string
  lastFailedAt: string
}

/** What the API counts at a destination, or `undefined` where nothing failed. */
export async function failedAt(
  request: APIRequestContext,
  destinationId: string
): Promise<AtDestination | undefined> {
  const stats = (await (await request.get("/api/stats")).json()) as {
    failed: { byDestination: AtDestination[] }
  }
  return stats.failed.byDestination.find((at) => at.destinationId === destinationId)
}

/** How many deliveries failed at a destination that nothing repeats. */
export const failedCount = async (request: APIRequestContext, destinationId: string) =>
  (await failedAt(request, destinationId))?.count ?? 0

/**
 * A destination where deliveries failed, each at its only attempt: a source connected to it
 * with one attempt, and webhooks to the source.
 *
 * @param url where the destination is, one that fails
 * @param count how many deliveries fail
 * @param more other settings of the destination
 */
export async function failingDestination(
  request: APIRequestContext,
  url: string,
  count: number,
  more: Record<string, unknown> = {}
) {
  const source = await createSource(request)
  const destination = await createDestination(request, url, more)
  const connection = await createConnection(request, source, destination, {
    retryPolicy: { maxAttempts: 1 },
  })
  for (let i = 0; i < count; i++) {
    await sendWebhook(request, source)
  }
  await expect.poll(() => failedCount(request, destination.id), { timeout: 20_000 }).toBe(count)
  return { source, destination, connection }
}

/**
 * Has the page ask for the stats now, and waits for the answer. The sidebar asks every 5
 * seconds after its last answer, so what changes before then was asked for by something else.
 */
export async function statsJustAsked(page: Page) {
  const asked = page.waitForResponse((response) => response.url().endsWith("/api/stats"))
  await comeBack(page)
  await (await asked).finished()
}

/** The page of the failed deliveries, as a test finds its parts. */
export function failedPage(page: Page) {
  const main = page.getByRole("main")
  const table = main.getByRole("table", { name: "Failed deliveries by destination" })
  const dialog = page.getByRole("alertdialog")
  const row = (name: string) =>
    table.locator("tbody tr").filter({ has: page.getByRole("link", { name, exact: true }) })
  const which = dialog.getByRole("combobox", { name: "Which ones" })
  return {
    table,
    rows: table.locator("tbody tr"),
    /** The row of a destination, found by the link with its name. */
    row,
    cell: (name: string, column: number) => row(name).locator("td").nth(column),
    retry: (name: string) =>
      main.getByRole("button", { name: `Retry the failed deliveries to ${name}`, exact: true }),
    nothing: main.locator('[data-slot="empty"]'),
    loading: main.getByRole("status", { name: "Loading failed deliveries" }),
    problem: main.getByRole("alert"),
    failedEvents: main.getByRole("link", { name: "Events with a failed delivery" }),
    guide: main.getByRole("link", { name: "What a retry sends" }),
    toast: page.locator("[data-sonner-toast]"),
    /**
     * The row of a destination and the word that nothing failed, behind the question. While a
     * dialog is open, the page behind it is hidden from the roles.
     */
    rowBehind: (name: string) => page.locator("main tbody tr").filter({ hasText: name }),
    nothingBehind: page.locator('main [data-slot="empty"]'),
    /** What scrolls the table sideways when it is wider than the page. */
    tableBox: page.locator('main [data-slot="table-container"]'),

    /** The question before a retry. */
    dialog,
    which,
    /** What the field of the while shows as chosen. Its button has an arrow next to that. */
    chosen: which.locator('[data-slot="select-value"]'),
    send: dialog.getByRole("button", { name: "Retry", exact: true }),
    cancel: dialog.getByRole("button", { name: "Cancel" }),
    refusal: dialog.getByRole("alert"),
  }
}
