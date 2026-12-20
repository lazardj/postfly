import type { Page } from "@playwright/test"

/** The dashboard, as a test finds its parts. */
export function dashboardPage(page: Page) {
  const main = page.getByRole("main")
  const now = main.getByRole("region", { name: "Deliveries right now" })
  return {
    /** The deliveries of right now: a link for each state, with its number. */
    now,
    numbers: now.getByRole("link"),
    /** The link of a state, by the words of its badge. */
    number: (state: string) => now.getByRole("link", { name: new RegExp(`^${state}`) }),
    /** The numbers themselves, in their order. */
    counts: now.getByText(/^\d[\d,]*$/),
    loading: now.getByRole("status", { name: "Loading the deliveries" }),
    problem: now.getByRole("alert"),
  }
}
