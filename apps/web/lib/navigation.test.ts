import { existsSync, readFileSync } from "node:fs"

import { WebhookIcon } from "lucide-react"
import { describe, expect, test } from "vitest"

import { HOME_PATH } from "./auth/guard"
import * as navigation from "./navigation"
import {
  API_KEYS_PATH,
  breadcrumbs,
  connectionPath,
  connectionsPath,
  countLabel,
  destinationPath,
  DOCS_URL,
  eventPath,
  FAILED_DELIVERIES_PATH,
  isActive,
  GUIDES,
  MAIN_NAV,
  NEW_CONNECTION_PATH,
  NEW_DESTINATION_PATH,
  newConnectionPath,
  NEW_SOURCE_PATH,
  SETTINGS_NAV,
  sourcePath,
} from "./navigation"

const WEB = new URL("../", import.meta.url)
const ROOT = new URL("../../", WEB)
const ALL = [...MAIN_NAV, SETTINGS_NAV]

/** The file of the page of a path, among the pages for the signed-in admin. */
const pageOf = (path: string) => new URL(`app/(app)${path}/page.tsx`, WEB)

describe("the sidebar", () => {
  test("has the pages of Postfly, in this order", () => {
    expect(MAIN_NAV.map((item) => item.title)).toEqual([
      "Dashboard",
      "Events",
      "Failed deliveries",
      "Sources",
      "Destinations",
      "Connections",
    ])
  })

  test("starts with the page that a visitor starts at", () => {
    expect(MAIN_NAV[0]?.href).toBe(HOME_PATH)
  })

  test("keeps the settings apart", () => {
    expect(SETTINGS_NAV.title).toBe("Settings")
    expect(MAIN_NAV).not.toContain(SETTINGS_NAV)
  })

  test.each(ALL)("leads to a page that there is: $href", ({ href }) => {
    expect(existsSync(pageOf(href))).toBe(true)
  })

  test("has no two items with one path, one title or one icon", () => {
    expect(new Set(ALL.map((item) => item.href)).size).toBe(ALL.length)
    expect(new Set(ALL.map((item) => item.title)).size).toBe(ALL.length)
    expect(new Set(ALL.map((item) => item.icon)).size).toBe(ALL.length)
  })

  test("shows the sign of a webhook at the sources, where webhooks arrive", () => {
    expect(MAIN_NAV.find((item) => item.title === "Sources")?.icon).toBe(WebhookIcon)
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

  test("lead to the guides in the repository that CONTRIBUTING.md names", () => {
    const contributing = readFileSync(new URL("CONTRIBUTING.md", ROOT), "utf8")
    const repository = /git clone (https:\/\/github\.com\/[\w-]+\/[\w-]+)\.git/.exec(
      contributing
    )?.[1]

    expect(repository).toBeDefined()
    expect(DOCS_URL).toBe(`${repository}/tree/main/docs`)
    expect(existsSync(new URL("docs/", ROOT))).toBe(true)
  })
})

describe("a link to a guide", () => {
  test.each(GUIDES)("leads to a heading that the guide has, as GitHub names it: %s", (link) => {
    const [guide = "", heading] = link.slice(DOCS_URL.length + 1).split("#")
    const text = readFileSync(new URL(`docs/${guide}`, ROOT), "utf8")
    const headings = [...text.matchAll(/^#{1,6} (.+)$/gm)].map((match) =>
      (match[1] ?? "")
        .toLowerCase()
        .replace(/[^\w\- ]/g, "")
        .replaceAll(" ", "-")
    )

    expect(link.startsWith(`${DOCS_URL}/`)).toBe(true)
    expect(heading).toBeDefined()
    expect(headings).toContain(heading)
  })
  test("is among those that are checked, whichever it is", () => {
    const links = Object.entries(navigation)
      .filter(([name]) => name.endsWith("_GUIDE"))
      .map(([, link]) => String(link))

    expect(links.length).toBeGreaterThan(0)
    expect([...GUIDES].sort()).toEqual(links.sort())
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

  test("of the page of an event lead back to the events, and name the event", () => {
    const crumbs = breadcrumbs("/events/view", "?id=0193a6b2-7c1e-7000-8000-1a2b3c4d5e6f")

    expect(crumbs).toEqual([{ title: "Events", href: "/events" }, { title: "0193a6b2…5e6f" }])
  })

  test("of the page of an event are the same with a slash at the end", () => {
    expect(breadcrumbs("/events/view/", "id=abc")).toEqual([
      { title: "Events", href: "/events" },
      { title: "abc" },
    ])
  })

  test.each(["", "?id=", "?other=1"])("call an event without an id an event: %j", (search) => {
    expect(breadcrumbs("/events/view", search)).toEqual([
      { title: "Events", href: "/events" },
      { title: "Event" },
    ])
  })

  test("have a short step for an id that is none, however long", () => {
    const [, step] = breadcrumbs("/events/view", `?id=${"x".repeat(5000)}`)

    expect(step?.title).toHaveLength(13)
  })

  test("of another path below a page are those of the page", () => {
    expect(breadcrumbs("/events/nothing", "?id=abc")).toEqual([{ title: "Events" }])
    expect(breadcrumbs("/sources/nothing", "?id=abc")).toEqual([{ title: "Sources" }])
    expect(breadcrumbs("/destinations/nothing", "?id=abc")).toEqual([{ title: "Destinations" }])
  })

  test("of the page for a new source lead back to the sources", () => {
    expect(breadcrumbs("/sources/new")).toEqual([
      { title: "Sources", href: "/sources" },
      { title: "New source" },
    ])
    expect(breadcrumbs("/sources/new/", "?id=abc")).toEqual([
      { title: "Sources", href: "/sources" },
      { title: "New source" },
    ])
  })

  test("of the page of a source name the source, by its id until its name is known", () => {
    const id = "0193a6b2-7c1e-7000-8000-1a2b3c4d5e6f"

    expect(breadcrumbs("/sources/view", `?id=${id}`)).toEqual([
      { title: "Sources", href: "/sources" },
      { title: "0193a6b2…5e6f", named: { kind: "source", id } },
    ])
  })

  test.each(["", "?id=", "?other=1"])("call a source without an id a source: %j", (search) => {
    expect(breadcrumbs("/sources/view", search)).toEqual([
      { title: "Sources", href: "/sources" },
      { title: "Source" },
    ])
  })

  test("of the page for a new destination lead back to the destinations", () => {
    expect(breadcrumbs("/destinations/new")).toEqual([
      { title: "Destinations", href: "/destinations" },
      { title: "New destination" },
    ])
  })

  test("of the page of a destination name it, by its id until its name is known", () => {
    const id = "0193a6b2-7c1e-7000-8000-1a2b3c4d5e6f"

    expect(breadcrumbs("/destinations/view/", `?id=${id}`)).toEqual([
      { title: "Destinations", href: "/destinations" },
      { title: "0193a6b2…5e6f", named: { kind: "destination", id } },
    ])
  })

  test.each(["", "?id=", "?other=1"])(
    "call a destination without an id a destination: %j",
    (search) => {
      expect(breadcrumbs("/destinations/view", search)).toEqual([
        { title: "Destinations", href: "/destinations" },
        { title: "Destination" },
      ])
    }
  )

  test("of the page for a new connection lead back to the connections", () => {
    expect(breadcrumbs("/connections/new", "?source=abc")).toEqual([
      { title: "Connections", href: "/connections" },
      { title: "New connection" },
    ])
  })

  test("of the page of a connection name it, by its id until its name is known", () => {
    const id = "0193a6b2-7c1e-7000-8000-1a2b3c4d5e6f"

    expect(breadcrumbs("/connections/view", `?id=${id}`)).toEqual([
      { title: "Connections", href: "/connections" },
      { title: "0193a6b2…5e6f", named: { kind: "connection", id } },
    ])
  })

  test.each(["", "?id=", "?other=1"])(
    "call a connection without an id a connection: %j",
    (search) => {
      expect(breadcrumbs("/connections/view", search)).toEqual([
        { title: "Connections", href: "/connections" },
        { title: "Connection" },
      ])
    }
  )

  test("of the list of connections, narrowed or not, are those of the list", () => {
    expect(breadcrumbs("/connections", "?source=abc")).toEqual([{ title: "Connections" }])
  })
})

describe("the addresses of the pages of the sources", () => {
  test("name a source in the query string", () => {
    expect(sourcePath("0193a6b2-7c1e-7000-8000-1a2b3c4d5e6f")).toBe(
      "/sources/view?id=0193a6b2-7c1e-7000-8000-1a2b3c4d5e6f"
    )
    expect(new URLSearchParams(sourcePath("a&b=c#d e").split("?")[1]).get("id")).toBe("a&b=c#d e")
  })

  test("are the addresses of pages that there are, below the sources", () => {
    for (const path of [NEW_SOURCE_PATH, sourcePath("x").split("?")[0] ?? ""]) {
      expect(existsSync(pageOf(path)), path).toBe(true)
      expect(isActive("/sources", path)).toBe(true)
    }
  })

  test("are the ones whose breadcrumbs say where the visitor is", () => {
    const [path = "", search = ""] = sourcePath("abc").split("?")

    expect(breadcrumbs(path, search).at(-1)).toEqual({
      title: "abc",
      named: { kind: "source", id: "abc" },
    })
    expect(breadcrumbs(NEW_SOURCE_PATH).at(-1)).toEqual({ title: "New source" })
  })
})

describe("the address of the page of an event", () => {
  test("names the event in its query string", () => {
    expect(eventPath("0193a6b2-7c1e-7000-8000-1a2b3c4d5e6f")).toBe(
      "/events/view?id=0193a6b2-7c1e-7000-8000-1a2b3c4d5e6f"
    )
  })

  test("is the address of a page that there is, below the events", () => {
    const path = eventPath("x").split("?")[0] ?? ""

    expect(existsSync(pageOf(path))).toBe(true)
    expect(isActive("/events", path)).toBe(true)
  })

  test("has an id that is none as one value", () => {
    expect(eventPath("a&b=c#d e")).toBe("/events/view?id=a%26b%3Dc%23d%20e")
    expect(new URLSearchParams(eventPath("a&b=c#d e").split("?")[1]).get("id")).toBe("a&b=c#d e")
  })

  test("is the one whose breadcrumbs name the event", () => {
    const [path = "", search = ""] = eventPath("0193a6b2-7c1e-7000-8000-1a2b3c4d5e6f").split("?")

    expect(breadcrumbs(path, search).at(-1)).toEqual({ title: "0193a6b2…5e6f" })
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

describe("the addresses of the pages of the destinations", () => {
  test("name a destination in the query string", () => {
    expect(destinationPath("0193a6b2-7c1e-7000-8000-1a2b3c4d5e6f")).toBe(
      "/destinations/view?id=0193a6b2-7c1e-7000-8000-1a2b3c4d5e6f"
    )
    expect(new URLSearchParams(destinationPath("a&b=c#d e").split("?")[1]).get("id")).toBe(
      "a&b=c#d e"
    )
  })

  test("are the addresses of pages that there are, below the destinations", () => {
    for (const path of [NEW_DESTINATION_PATH, destinationPath("x").split("?")[0] ?? ""]) {
      expect(existsSync(pageOf(path)), path).toBe(true)
      expect(isActive("/destinations", path)).toBe(true)
    }
  })

  test("are the ones whose breadcrumbs say where the visitor is", () => {
    const [path = "", search = ""] = destinationPath("abc").split("?")

    expect(breadcrumbs(path, search).at(-1)).toEqual({
      title: "abc",
      named: { kind: "destination", id: "abc" },
    })
    expect(breadcrumbs(NEW_DESTINATION_PATH).at(-1)).toEqual({ title: "New destination" })
  })
})

describe("the addresses of the pages of the connections", () => {
  test("name a connection in the query string", () => {
    expect(connectionPath("0193a6b2-7c1e-7000-8000-1a2b3c4d5e6f")).toBe(
      "/connections/view?id=0193a6b2-7c1e-7000-8000-1a2b3c4d5e6f"
    )
    expect(new URLSearchParams(connectionPath("a&b=c#d e").split("?")[1]).get("id")).toBe(
      "a&b=c#d e"
    )
  })

  test("are the addresses of pages that there are, below the connections", () => {
    for (const path of [
      NEW_CONNECTION_PATH,
      connectionPath("x").split("?")[0] ?? "",
      connectionsPath({ source: "x" }).split("?")[0] ?? "",
      newConnectionPath({ source: "x" }).split("?")[0] ?? "",
    ]) {
      expect(existsSync(pageOf(path)), path).toBe(true)
      expect(isActive("/connections", path)).toBe(true)
    }
  })

  test("narrow the list and start the new form with the ends that they name", () => {
    expect(connectionsPath()).toBe("/connections")
    expect(connectionsPath({ source: "a" })).toBe("/connections?source=a")
    expect(connectionsPath({ destination: "b" })).toBe("/connections?destination=b")
    expect(newConnectionPath()).toBe("/connections/new")
    expect(newConnectionPath({ source: "a", destination: "b" })).toBe(
      "/connections/new?source=a&destination=b"
    )
  })

  test("have an end that is none as one value", () => {
    const query = connectionsPath({ source: "a&destination=c#d e" }).split("?")[1]

    expect([...new URLSearchParams(query)]).toEqual([["source", "a&destination=c#d e"]])
  })

  test("are the ones whose breadcrumbs say where the visitor is", () => {
    const [path = "", search = ""] = connectionPath("abc").split("?")

    expect(breadcrumbs(path, search).at(-1)).toEqual({
      title: "abc",
      named: { kind: "connection", id: "abc" },
    })
    expect(breadcrumbs(NEW_CONNECTION_PATH).at(-1)).toEqual({ title: "New connection" })
  })
})
