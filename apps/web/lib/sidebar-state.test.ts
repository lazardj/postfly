import { readFileSync } from "node:fs"

import { describe, expect, test } from "vitest"

import { SIDEBAR_COOKIE, sidebarOpenIn } from "./sidebar-state"

const SIDEBAR = new URL("../../../packages/ui/src/components/sidebar.tsx", import.meta.url)

describe("the sidebar", () => {
  test("is open for a visitor who never closed it", () => {
    expect(sidebarOpenIn("")).toBe(true)
  })

  test("is closed for a visitor who closed it", () => {
    expect(sidebarOpenIn(`XSRF-TOKEN=abc; ${SIDEBAR_COOKIE}=false`)).toBe(false)
  })

  test("is open for a visitor who opened it again", () => {
    expect(sidebarOpenIn(`${SIDEBAR_COOKIE}=true`)).toBe(true)
  })

  test("is open if the cookie has something else", () => {
    expect(sidebarOpenIn(`${SIDEBAR_COOKIE}=maybe`)).toBe(true)
  })

  test("does not go by another cookie", () => {
    expect(sidebarOpenIn("other_sidebar_state=false")).toBe(true)
  })
})

describe("the cookie", () => {
  const source = readFileSync(SIDEBAR, "utf8")

  test("has the name under which the sidebar of the UI package writes it", () => {
    expect(source).toContain(`const SIDEBAR_COOKIE_NAME = "${SIDEBAR_COOKIE}"`)
  })

  test("is written as the text of true or false, for every path", () => {
    expect(source).toContain("document.cookie = `${SIDEBAR_COOKIE_NAME}=${openState}; path=/;")
  })
})
