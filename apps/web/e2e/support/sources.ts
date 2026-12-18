import { execFileSync } from "node:child_process"

import type { APIRequestContext, Locator, Page } from "@playwright/test"

import { chooseFrom } from "./shell"

/** A source as the API shows it. */
export interface SourceView {
  id: string
  slug: string
  name: string
  verifier: string
  verifierConfig: Record<string, unknown>
  secretSet: boolean
  secretHint: string | null
  dedupeMode: string
  dedupeHeader: string | null
  enabled: boolean
}

/** A source as the API has it now. */
export const sourceOf = async (request: APIRequestContext, id: string) =>
  (await (await request.get(`/api/sources/${id}`)).json()) as SourceView

/** The sources as the API has them now. */
export const allSources = async (request: APIRequestContext) =>
  ((await (await request.get("/api/sources")).json()) as { items: SourceView[] }).items

/** The id of the source that the address of the page names. */
export const idInAddress = (page: Page) => new URL(page.url()).searchParams.get("id") ?? ""

/**
 * Runs a command of an example in a shell of this machine, as its reader would, and gives back
 * what it wrote. The examples send to the Postfly of the tests and nowhere else.
 */
export const run = (command: string) =>
  execFileSync("sh", ["-c", command], {
    encoding: "utf8",
    timeout: 30_000,
    stdio: ["ignore", "pipe", "pipe"],
  })

/** The parts of the pages of the sources, as a test finds them. */
export function sourcePages(page: Page) {
  const main = page.getByRole("main")
  const table = main.getByRole("table", { name: "Sources" })
  const part = (name: string) => main.getByRole("region", { name, exact: true })
  const field = (label: string) =>
    main.locator('[data-slot="field"]').filter({
      has: page.locator(`label:text-is("${label}")`),
    })
  const secretDialog = page.getByRole("dialog")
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
    newSource: main.getByRole("link", { name: "New source" }),
    nothing: main.locator('[data-slot="empty"]'),
    loadingList: main.getByRole("status", { name: "Loading sources" }),

    /** The fields of the form, of a new source and of one that there is. */
    name: main.getByLabel("Name", { exact: true }),
    slug: main.getByLabel("Slug", { exact: true }),
    verifier: main.getByRole("combobox", { name: "Verifier" }),
    tolerance: main.getByLabel("Tolerance in seconds"),
    hmacHeader: main.getByLabel("Header", { exact: true }),
    hash: main.getByRole("combobox", { name: "Hash" }),
    encoding: main.getByRole("combobox", { name: "Encoding" }),
    prefix: main.getByLabel("Prefix", { exact: true }),
    secret: main.getByLabel("Secret", { exact: true }),
    dedupe: main.getByRole("combobox", { name: "Recognize a webhook that is sent twice" }),
    dedupeHeader: main.getByLabel("Dedupe header"),
    enabled: main.getByRole("switch", { name: "Enabled" }),
    /** One field with its label, what the page says about it and what the API said. */
    field,
    /** The options of the hmac verifier, which the API refuses as one. */
    signature: main.locator('[data-slot="field-set"]'),
    /** Everything that the API said about the last request. */
    refusals: main.locator("form").getByRole("alert"),
    /** What a field with things to choose from shows as chosen. Its button has an arrow too. */
    chosen: (select: Locator) => select.locator('[data-slot="select-value"]'),
    /** Chooses one of the things that a field offers. */
    choose: (select: Locator, option: string) => chooseFrom(page, select, option),
    create: main.getByRole("button", { name: "Create source" }),
    cancel: main.getByRole("link", { name: "Cancel" }),
    save: main.getByRole("button", { name: "Save changes" }),
    discard: main.getByRole("button", { name: "Discard changes" }),

    /** The page of one source. */
    status: main.locator("h1 + p"),
    events: main.getByRole("link", { name: "Its events" }),
    sendTo: part("Where to send webhooks"),
    settings: part("Settings"),
    url: main.getByLabel("The URL of the source"),
    copyUrl: main.getByRole("button", { name: /^Cop(y|ied) the URL$/ }),
    example: main.getByLabel("A request to try the source with"),
    copyExample: main.getByRole("button", { name: /^Cop(y|ied) the command$/ }),
    makeSecret: main.getByRole("button", { name: "Make a secret" }),
    secretDialog,
    confirmSecret: secretDialog.getByRole("button", { name: "Make a secret" }),
    newSecret: secretDialog.getByLabel("The new secret"),
    copySecret: secretDialog.getByRole("button", { name: /^Cop(y|ied) the secret$/ }),
    done: secretDialog.getByRole("button", { name: "Done" }),
    remove: main.getByRole("button", { name: "Delete source" }),
    deleteDialog,
    confirmDelete: deleteDialog.getByRole("button", { name: "Delete source" }),
    loading: page.getByRole("status", { name: "Loading the source" }),
    problem: main.getByRole("alert"),
    toast: page.locator("[data-sonner-toast]"),
  }
}
