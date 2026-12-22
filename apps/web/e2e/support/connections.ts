import { type APIRequestContext, type Locator, type Page } from "@playwright/test"

import { chooseFrom } from "./shell"

/** A filter rule as the API takes it and shows it. */
export interface Rule {
  path?: string
  header?: string
  op: string
  value?: unknown
}

/** A connection as the API shows it. */
export interface ConnectionView {
  id: string
  sourceId: string
  destinationId: string
  name: string | null
  filterRules: Rule[]
  retryPolicy: { maxAttempts: number; schedule: string[]; jitter: number; retryOn4xx: boolean }
  enabled: boolean
}

/** The retry policy that Postfly gives a connection, as the guide to the retries says. */
export const DEFAULT_POLICY = {
  maxAttempts: 8,
  schedule: ["10s", "30s", "2m", "10m", "1h", "6h", "12h"],
  jitter: 0.2,
  retryOn4xx: false,
}

/** A connection as the API has it now. */
export const connectionOf = async (request: APIRequestContext, id: string) =>
  (await (await request.get(`/api/connections/${id}`)).json()) as ConnectionView

/** The connections as the API has them now, narrowed as the query string says. */
export const allConnections = async (request: APIRequestContext, query = "") =>
  ((await (await request.get(`/api/connections${query}`)).json()) as { items: ConnectionView[] })
    .items

/** The parts of the pages of the connections, as a test finds them. */
export function connectionPages(page: Page) {
  const main = page.getByRole("main")
  const table = main.getByRole("table", { name: "Connections" })
  const field = (label: string) =>
    main.locator('[data-slot="field"]').filter({
      has: page.locator(`label:text-is("${label}")`),
    })
  const fieldSet = (legend: string) =>
    main.locator('[data-slot="field-set"]').filter({
      has: page.locator(`legend:text-is("${legend}")`),
    })
  const rules = fieldSet("Filter rules")
  const retries = fieldSet("Retries")
  const rule = (n: number) => rules.getByRole("group", { name: `Rule ${n}`, exact: true })
  const deleteDialog = page.getByRole("alertdialog")
  const chosen = (select: Locator) => select.locator('[data-slot="select-value"]')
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
    newConnection: main.getByRole("link", { name: "New connection" }),
    showAll: main.getByRole("link", { name: "Show all connections" }),
    nothing: main.locator('[data-slot="empty"]'),
    loadingList: main.getByRole("status", { name: "Loading connections" }),
    loadingSources: main.getByRole("status", { name: "Loading the sources" }),
    loadingDestinations: main.getByRole("status", { name: "Loading the destinations" }),

    /** The fields of the form, of a new connection and of one that there is. */
    source: main.getByRole("combobox", { name: "Source" }),
    destination: main.getByRole("combobox", { name: "Destination" }),
    name: main.getByLabel("Name", { exact: true }),
    rules,
    rule,
    /** The rules. Each field of a rule is a group too, without a name. */
    rulesOf: rules.getByRole("group", { name: /^Rule \d+$/ }),
    target: (n: number) => rule(n).getByRole("combobox", { name: "Look at" }),
    /** The path of a rule, or the name of its header. */
    where: (n: number) => rule(n).getByLabel(/^(Path|Header name)$/),
    condition: (n: number) => rule(n).getByRole("combobox", { name: "Condition" }),
    kind: (n: number) => rule(n).getByRole("combobox", { name: "Type" }),
    value: (n: number) => rule(n).getByLabel("Value", { exact: true }),
    values: (n: number) => rule(n).getByLabel("Values, one per line"),
    removeRule: (n: number) => main.getByRole("button", { name: `Remove rule ${n}` }),
    addRule: main.getByRole("button", { name: "Add rule" }),
    retries,
    maxAttempts: main.getByLabel("Attempts at most"),
    schedule: main.getByLabel("Waits", { exact: true }),
    jitter: main.getByLabel("Jitter"),
    retryOn4xx: main.getByRole("switch", { name: "Retry 4xx answers" }),
    enabled: main.getByRole("switch", { name: "Enabled" }),
    /** One field with its label, what the page says about it and what the API said. */
    field,
    /** Everything that the API, or the form, said about the last request. */
    refusals: main.locator("form").getByRole("alert"),
    create: main.getByRole("button", { name: "Create connection" }),
    cancel: main.getByRole("link", { name: "Cancel" }),
    save: main.getByRole("button", { name: "Save changes" }),
    discard: main.getByRole("button", { name: "Discard changes" }),
    chosen,
    choose: (select: Locator, option: string) => chooseFrom(page, select, option),

    /** The page of one connection. */
    status: main.locator("h1 + p"),
    badge: main.locator("h1 + p").locator('[data-slot="badge"]'),
    warning: main.getByText("The connection is disabled:"),
    settings: main.getByRole("region", { name: "Settings", exact: true }),
    remove: main.getByRole("button", { name: "Delete connection" }),
    deleteDialog,
    confirmDelete: deleteDialog.getByRole("button", { name: "Delete connection" }),
    loading: page.getByRole("status", { name: "Loading the connection" }),
    problem: main.getByRole("alert"),
    toast: page.locator("[data-sonner-toast]"),
  }
}
