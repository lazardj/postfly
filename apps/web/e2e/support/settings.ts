import type { APIRequestContext, Page } from "@playwright/test"

import { send } from "./admin"
import { unique } from "./data"

/** A key as the list of the API shows it. */
export interface KeyView {
  id: string
  name: string
  prefix: string
  createdAt: string
  lastUsedAt: string | null
  revokedAt: string | null
}

/** Creates an API key through the API, and gives the key with what the list shows of it. */
export async function createKey(
  request: APIRequestContext,
  name = unique("Key")
): Promise<KeyView & { key: string }> {
  return (await send(request, "POST", "/api/api-keys", { name })).json()
}

/** Every key, as the API lists them. */
export const allKeys = async (request: APIRequestContext) =>
  ((await (await request.get("/api/api-keys")).json()) as { items: KeyView[] }).items

/**
 * What the API answers a request for the sources that comes with a key. The key alone counts:
 * the cookie of the sign-in that comes with it does not.
 */
export const statusWith = async (request: APIRequestContext, key: string) =>
  (await request.get("/api/sources", { headers: { Authorization: `Bearer ${key}` } })).status()

/** The settings page, as a test finds its parts. */
export function settingsPage(page: Page) {
  const main = page.getByRole("main")
  const keys = main.getByRole("region", { name: "API keys" })
  const table = keys.getByRole("table", { name: "API keys" })
  const dialog = page.getByRole("dialog")
  const alert = page.getByRole("alertdialog")
  const row = (name: string) => table.locator("tbody tr").filter({ hasText: name })
  return {
    keys,
    table,
    rows: table.locator("tbody tr"),
    row,
    cell: (name: string, column: number) => row(name).locator("td").nth(column),
    /** The row of a key behind a dialog, which hides the page from the roles. */
    rowBehind: (name: string) => page.locator("main tbody tr").filter({ hasText: name }),
    tableBox: page.locator('main [data-slot="table-container"]'),
    revoke: (name: string) => main.getByRole("button", { name: `Revoke ${name}`, exact: true }),
    nothing: keys.locator('[data-slot="empty"]'),
    loading: main.getByRole("status", { name: "Loading API keys" }),
    problem: keys.getByRole("alert"),
    guide: keys.getByRole("link", { name: "what a key can do" }),
    toast: page.locator("[data-sonner-toast]"),

    /** The question that creates a key, and the answer with the key. */
    create: main.getByRole("button", { name: "Create API key" }),
    dialog,
    name: dialog.getByLabel("Name"),
    nameField: dialog.locator('[data-slot="field"]'),
    send: dialog.getByRole("button", { name: "Create key" }),
    cancel: dialog.getByRole("button", { name: "Cancel" }),
    refused: dialog.locator('[data-slot="field-error"]'),
    newKey: dialog.getByLabel("The new API key"),
    copyKey: dialog.getByRole("button", { name: /^Cop(y|ied) the key$/ }),
    done: dialog.getByRole("button", { name: "Done" }),

    /** The question before a revocation. */
    alert,
    confirmRevoke: alert.getByRole("button", { name: "Revoke key" }),
    cancelRevoke: alert.getByRole("button", { name: "Cancel" }),
    revokeRefusal: alert.getByRole("alert"),

    /** What the instance is. */
    instance: main.getByRole("region", { name: "This instance" }),
    /** What the instance says about one thing, by what that is called. */
    fact: (name: string) =>
      main
        .getByRole("region", { name: "This instance" })
        .locator("dl > div")
        .filter({ has: page.locator(`dt:text-is("${name}")`) })
        .locator("dd"),
  }
}
