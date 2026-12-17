import type { Locator, Page } from "@playwright/test"

import { atRest } from "./shell"

/** The parts of the list of events, as a test finds them. */
export function eventList(page: Page) {
  const table = page.getByRole("table", { name: "Events" })
  const rows = table.locator("tbody tr")
  const choose = async (filter: Locator, option: string) => {
    await filter.click()
    await atRest(page.getByRole("listbox"))
    await page.getByRole("option", { name: option, exact: true }).click()
  }
  /** What a filter shows as chosen. Its button has an arrow next to that. */
  const chosen = (filter: Locator) => filter.locator('[data-slot="select-value"]')
  return {
    table,
    rows,
    /** The row of an event, by its whole id. */
    row: (eventId: string) => rows.filter({ has: page.locator(`code[title="${eventId}"]`) }),
    /** The ids of the events on the screen, from the top. */
    ids: () =>
      rows.locator("code").evaluateAll((codes) => codes.map((code) => code.getAttribute("title"))),
    search: page.getByRole("searchbox", { name: "Search events" }),
    source: page.getByRole("combobox", { name: "Source" }),
    state: page.getByRole("combobox", { name: "State" }),
    time: page.getByRole("combobox", { name: "Time" }),
    choose,
    chosen,
    /** The button next to the filters. A list with nothing in it has one of its own. */
    clear: page
      .getByRole("group", { name: "Filters" })
      .getByRole("button", { name: "Clear filters" }),
    pause: page.getByRole("button", { name: "Pause" }),
    resume: page.getByRole("button", { name: "Resume" }),
    older: page.getByRole("button", { name: "Older" }),
    newer: page.getByRole("button", { name: "Newer" }),
    pager: page.getByRole("navigation", { name: "Pages of the list" }),
    loading: page.getByRole("status", { name: "Loading events" }),
    // In the page: Next.js has an alert of its own outside it, which says where a link led.
    problem: page.getByRole("main").getByRole("alert"),
    nothing: page.locator('[data-slot="empty"]'),
    /** The line that says how the list is kept up to date. */
    note: (words: string | RegExp) => page.getByRole("status").filter({ hasText: words }),
    badges: (row: Locator) => row.locator('[data-slot="badge"]'),
  }
}

/** The query strings of the requests for the list that a page sends from now on. */
export function listRequests(page: Page) {
  const asked: URLSearchParams[] = []
  page.on("request", (request) => {
    const url = new URL(request.url())
    if (url.pathname === "/api/events") {
      asked.push(url.searchParams)
    }
  })
  return asked
}

/**
 * How well the text of an element can be read on what is behind it: the contrast of the two
 * colors as WCAG works it out, from 1 (none) to 21 (black on white). 4.5 is what text needs.
 *
 * The colors are painted, one over the other as the page does it, and read back as a pixel:
 * that turns every way of writing a color into numbers, and takes care of a background that
 * lets the one behind it through.
 */
export function contrastOf(text: Locator): Promise<number> {
  return text.evaluate((element) => {
    const canvas = document.createElement("canvas")
    canvas.width = canvas.height = 1
    const context = canvas.getContext("2d", { willReadFrequently: true })
    if (!context) {
      throw new Error("no canvas to paint on")
    }
    const paint = (color: string) => {
      context.fillStyle = color
      context.fillRect(0, 0, 1, 1)
      return [...context.getImageData(0, 0, 1, 1).data].slice(0, 3)
    }
    const outside: Element[] = []
    for (let each: Element | null = element; each; each = each.parentElement) {
      outside.unshift(each)
    }
    paint("white")
    let behind = [255, 255, 255]
    for (const each of outside) {
      behind = paint(getComputedStyle(each).backgroundColor)
    }
    const letters = paint(getComputedStyle(element).color)
    const light = (color: number[]) => {
      const [red = 0, green = 0, blue = 0] = color.map((part) => {
        const share = part / 255
        return share <= 0.03928 ? share / 12.92 : ((share + 0.055) / 1.055) ** 2.4
      })
      return 0.2126 * red + 0.7152 * green + 0.0722 * blue
    }
    const [more = 0, less = 0] = [light(behind), light(letters)].sort((a, b) => b - a)
    return (more + 0.05) / (less + 0.05)
  })
}
