import { afterEach, describe, expect, test, vi } from "vitest"

import { cookieIn, pageCookies } from "./cookies"

afterEach(() => {
  vi.unstubAllGlobals()
})

describe("a cookie", () => {
  test("is found among the others", () => {
    expect(cookieIn("a=1; sidebar_state=false; b=2", "sidebar_state")).toBe("false")
  })

  test("is found without the spaces around it", () => {
    expect(cookieIn("a=1;  b = 2 ", "b")).toBe("2")
  })

  test("keeps the equals signs of its value", () => {
    expect(cookieIn("token=abc==", "token")).toBe("abc==")
  })

  test("is not decoded", () => {
    expect(cookieIn("token=a%20b", "token")).toBe("a%20b")
  })

  test("is not one whose name only ends or starts the same", () => {
    expect(cookieIn("my_sidebar_state=false; sidebar_state_old=false", "sidebar_state")).toBe(
      undefined
    )
  })

  test("can be empty", () => {
    expect(cookieIn("a=", "a")).toBe("")
  })

  test("is undefined where there are no cookies", () => {
    expect(cookieIn("", "a")).toBe(undefined)
  })

  test("is the first one, if the name is there twice", () => {
    expect(cookieIn("a=1; a=2", "a")).toBe("1")
  })
})

describe("the cookies of the page", () => {
  test("are those of the document", () => {
    vi.stubGlobal("document", { cookie: "a=1" })

    expect(pageCookies()).toBe("a=1")
  })

  test("are none where there is no page", () => {
    expect(pageCookies()).toBe("")
  })
})
