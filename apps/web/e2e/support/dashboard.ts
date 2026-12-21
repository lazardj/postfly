import type { Page } from "@playwright/test"

/** The dashboard, as a test finds its parts. */
export function dashboardPage(page: Page) {
  const main = page.getByRole("main")
  const now = main.getByRole("region", { name: "Deliveries right now" })
  const activity = main.getByRole("region", { name: "Activity" })
  const period = activity.getByRole("combobox", { name: "Period" })
  const webhooks = activity.getByRole("region", { name: "Webhooks" })
  const bySource = activity.getByRole("region", { name: "By source" })
  const chart = webhooks.locator('[data-slot="chart"]')
  const attempts = activity.getByRole("region", { name: "Delivery attempts" })
  const attemptChart = attempts.locator('[data-slot="chart"]')
  const rate = activity.getByRole("region", { name: "Success rate" })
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

    /** What came in during a period, and the period. */
    activity,
    period,
    /** What the choice of the period shows as chosen. Its button has an arrow next to that. */
    chosenPeriod: period.locator('[data-slot="select-value"]'),
    webhooks,
    /** What the card of the webhooks says about them: how many, when, and in which parts. */
    webhookSummary: webhooks.locator('[data-slot="card-description"]'),
    chart,
    /** The bars of the chart that have a height. */
    bars: chart.locator(".recharts-bar-rectangle path"),
    /** What the chart writes under its bars. */
    ticks: chart.locator(".recharts-xAxis-tick-labels text"),
    tooltip: chart.locator(".recharts-tooltip-wrapper"),
    /** The parts of the period as the table has them, for those who do not see the chart. */
    parts: webhooks.getByRole("table").locator("tbody tr"),
    /** The sources that received the most, and the line of the others. */
    sources: bySource.getByRole("listitem"),
    bySource,

    attempts,
    /** What the card of the attempts says about them: how many, when, and in which parts. */
    attemptSummary: attempts.locator('[data-slot="card-description"]'),
    attemptChart,
    /** The parts of the stacked bars that have a height, a result after the other. */
    segments: attemptChart.locator(".recharts-bar-rectangle path"),
    /** The parts of the bars of a result, by its place in the stack, from below. */
    segmentsOf: (place: number) => attemptChart.locator(".recharts-bar").nth(place).locator("path"),
    legend: attemptChart.locator(".recharts-legend-wrapper"),
    attemptTooltip: attemptChart.locator(".recharts-tooltip-wrapper"),
    attemptParts: attempts.getByRole("table").locator("tbody tr"),

    rate,
    /** The success rate itself, in percent. */
    rateNumber: rate.getByText(/^\d+(\.\d)?%$/),
    rateSummary: rate.locator('[data-slot="card-description"]'),
    /** What the attempts came to, a result after the other: its words and its number. */
    results: rate.getByRole("listitem"),

    activityLoading: activity.getByRole("status", { name: "Loading the activity" }),
    activityProblem: activity.getByRole("alert"),
  }
}
