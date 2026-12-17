import { existsSync, readFileSync } from "node:fs"

import { describe, expect, test } from "vitest"

import {
  API_KEYS_PATH,
  breadcrumbs,
  countLabel,
  DOCS_URL,
  FAILED_DELIVERIES_PATH,
  isActive,
  MAIN_NAV,
  SETTINGS_NAV,
} from "./navigation"

const WEB = new URL("../", import.meta.url)
const ROOT = new URL("../../", WEB)
const ALL = [...MAIN_NAV, SETTINGS_NAV]

/** The file of the page of a path, among the pages for the signed-in admin. */
const pageOf = (path: string) => new URL(`app/(app)${path}/page.tsx`, WEB)

describe("the sidebar", () => {
  test("has the pages of Postfly, in this order", () => {
    expect(MAIN_NAV.map((item) => item.title)).toEqual([
      "Events",
      "Failed deliveries",
      "Sources",
      "Destinations",
      "Connections",
    ])
  })

  test("keeps the settings apart", () => {
    expect(SETTINGS_NAV.title).toBe("Settings")
    expect(MAIN_NAV).not.toContain(SETTINGS_NAV)
  })

  test.each(ALL)("leads to a page that there is: $href", ({ href }) => {
    expect(existsSync(pageOf(href))).toBe(true)
  })

  test("has no two items with one path or one title", () => {
    expect(new Set(ALL.map((item) => item.href)).size).toBe(ALL.length)
    expect(new Set(ALL.map((item) => item.title)).size).toBe(ALL.length)
  })

  test("has no path that is below another one", () => {
    for (const item of ALL) {
      expect(ALL.filter((other) => isActive(other.href, item.href))).toEqual([item])
    }
  })

  test("has no path that the backend keeps for itself", () => {
    for (const { href } of ALL) {
      expect(href).not.toMatch(/^\/(api|in|actuator)(\/|$)/)
    }
  })

  test("counts the failed deliveries at their page", () => {
    expect(MAIN_NAV.map((item) => item.href)).toContain(FAILED_DELIVERIES_PATH)
  })
})

describe("the links of the user menu", () => {
  test("lead to the API keys on the page of the settings", () => {
    expect(API_KEYS_PATH.split("#")[0]).toBe(SETTINGS_NAV.href)
  })

  test("lead to the guides in the repository that the README names", () => {
    const readme = readFileSync(new URL("README.md", ROOT), "utf8")
    const repository = /git clone (https:\/\/github\.com\/[\w-]+\/[\w-]+)\.git/.exec(readme)?.[1]

    expect(repository).toBeDefined()
    expect(DOCS_URL).toBe(`${repository}/tree/main/docs`)
    expect(existsSync(new URL("docs/", ROOT))).toBe(true)
  })
})

describe("an item of the sidebar", () => {
  test.each([
    ["/events", "/events"],
    ["/events", "/events/"],
    ["/events", "/events/view"],
    ["/events", "/events/view/"],
    ["/settings", "/settings"],
  ])("%s is active at %s", (href, pathname) => {
    expect(isActive(href, pathname)).toBe(true)
  })

  test.each([
    ["/events", "/"],
    ["/events", "/eventsource"],
    ["/events", "/sources"],
    ["/events", "/sources/events"],
    ["/sources", "/"],
    ["/events", ""],
  ])("%s is not active at %s", (href, pathname) => {
    expect(isActive(href, pathname)).toBe(false)
  })

  test("is the only active one at its page", () => {
    for (const item of ALL) {
      expect(ALL.filter((other) => isActive(other.href, item.href))).toEqual([item])
    }
  })
})

describe("the breadcrumbs", () => {
  test.each(ALL)("of $href are its title, without a link", ({ href, title }) => {
    expect(breadcrumbs(href)).toEqual([{ title }])
  })

  test("are the same with a slash at the end", () => {
    expect(breadcrumbs("/sources/")).toEqual([{ title: "Sources" }])
  })

  test.each(["/", "/login", "/nothing-here", ""])("are empty at %j", (pathname) => {
    expect(breadcrumbs(pathname)).toEqual([])
  })
})

describe("the number of failed deliveries", () => {
  test.each([
    [1, "1"],
    [42, "42"],
    [999, "999"],
    [1000, "999+"],
    [250_000, "999+"],
  ])("%d is written %s", (count, label) => {
    expect(countLabel(count)).toBe(label)
  })

  test.each([0, undefined, -1])("%j is not shown", (count) => {
    expect(countLabel(count)).toBe(null)
  })
})
