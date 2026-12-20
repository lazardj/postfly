import { describe, expect, test } from "vitest"

import {
  redirectFor,
  safeNext,
  type Session,
  setupRedirect,
  signInPath,
  signInRedirect,
} from "./guard"

const ADMIN = { id: "0193a6b2-7c1e-7000-8000-000000000001", email: "admin@example.test" }
const signedIn: Session = { setupRequired: false, user: ADMIN }
const signedOut: Session = { setupRequired: false, user: null }
const noAdminYet: Session = { setupRequired: true, user: null }

/** What the sign-in page reads back out of the address. */
const nextOf = (path: string) => new URL(path, "http://postfly.test").searchParams.get("next")

describe("the sign-in page with a place to come back to", () => {
  test("names a page as it is", () => {
    expect(signInPath("/events")).toBe("/login?next=/events")
  })

  test("names a page below another one as it is", () => {
    expect(signInPath("/events/view")).toBe("/login?next=/events/view")
  })

  test.each([
    "/events",
    "/events/view?id=0193a6b2-7c1e-7000-8000-000000000001",
    "/events?source=a&state=FAILED&q=order 17",
    "/settings#api-keys",
    "/events?q=a%26b=c",
    "/events?q=50%",
    "/events?q=ä+ö",
  ])("is read back as %s", (current) => {
    expect(nextOf(signInPath(current))).toBe(current)
  })

  test("keeps a query string of the page out of its own", () => {
    const path = signInPath("/events?next=/sources&x=1")

    expect([...new URL(path, "http://postfly.test").searchParams.keys()]).toEqual(["next"])
  })
})

describe("a page for the signed-in admin", () => {
  test("keeps the admin", () => {
    expect(redirectFor(signedIn, "/events")).toBe(null)
  })

  test("sends a visitor who is not signed in to the sign-in page, and back afterwards", () => {
    expect(redirectFor(signedOut, "/events")).toBe("/login?next=/events")
  })

  test.each([
    ["/sources", "/login?next=/sources"],
    ["/events/view?id=17", "/login?next=/events/view%3Fid%3D17"],
    ["/settings#api-keys", "/login?next=/settings%23api-keys"],
  ])("sends a visitor at %s back to that page", (current, expected) => {
    expect(redirectFor(signedOut, current)).toBe(expected)
  })

  test("sends everybody to the setup while there is no admin", () => {
    expect(redirectFor(noAdminYet, "/events")).toBe("/setup")
  })

  test("sends to the setup even if a sign-in is still there", () => {
    expect(redirectFor({ setupRequired: true, user: ADMIN }, "/events")).toBe("/setup")
  })
})

/** Where a browser at Postfly ends up when it is told to go to this address. */
const reached = (address: string) => new URL(address, "https://postfly.example.test")

describe("the page after a sign-in", () => {
  test.each([
    "/events",
    "/sources",
    "/events/view?id=0193a6b2-7c1e-7000-8000-000000000001",
    "/events?source=a&state=FAILED",
    "/settings#api-keys",
    "/events?next=https://evil.test",
    "/events?q=https://evil.test",
    "/failed-deliveries/",
  ])("is the page of the app that next names: %s", (next) => {
    expect(safeNext(next)).toBe(next)
  })

  test.each([
    ["no next", null],
    ["no next", undefined],
    ["an empty next", ""],
    ["another site", "https://evil.test"],
    ["another site without its scheme", "//evil.test"],
    ["another site with a path", "https://evil.test/events"],
    ["another site behind a backslash", "/\\evil.test"],
    ["another site behind two backslashes", "\\\\evil.test"],
    ["another site behind a backslash and a slash", "\\/evil.test"],
    ["another site behind a tab", "/\t/evil.test"],
    ["another site behind a line break", "/\n/evil.test"],
    ["another site behind a dot", "/.//evil.test"],
    ["another site behind two dots", "/events/..//evil.test"],
    ["another site with a name and a password", "//admin:secret@evil.test"],
    ["a script", "javascript:alert(1)"],
    ["a script behind a space", " javascript:alert(1)"],
    ["data", "data:text/html,<script>alert(1)</script>"],
    ["a path without a slash", "sources"],
    ["a path below another one without a slash", "sources/view"],
    ["a query string without a path", "?source=a"],
    ["a query string with a path in it", "?to=/sources"],
    ["a path with a backslash in it", "/sources\\..\\x"],
    ["a path with a character that cannot be seen at its end", "/sources\u0000"],
    ["a path with a character that cannot be seen in it", "/sour\u0001ces"],
    ["a path with a tab in it", "/sour\tces"],
    ["a path with a line break at its end", "/sources\n"],
    ["a path with the character for deleting", "/sources\u007f"],
    ["the address of this site, written out", "http://postfly.invalid/sources"],
    ["the sign-in page", "/login"],
    ["the sign-in page with a next of its own", "/login?next=/sources"],
    ["the sign-in page with a slash", "/login/"],
    ["the setup", "/setup"],
    ["the API", "/api/auth/logout"],
    ["the API itself", "/api"],
    ["the address of a source", "/in/a-source"],
    ["the health of the server", "/actuator/health"],
    ["the API behind two dots", "/events/../api/sources"],
  ])("is the dashboard for %s", (_, next) => {
    expect(safeNext(next)).toBe("/dashboard")
  })

  test("is a path as a browser reads it", () => {
    expect(safeNext("/events/../sources?q=a b")).toBe("/sources?q=a%20b")
  })

  test("is a page that only starts like something of the backend", () => {
    expect(safeNext("/inbox")).toBe("/inbox")
    expect(safeNext("/api-keys")).toBe("/api-keys")
    expect(safeNext("/login-history")).toBe("/login-history")
  })

  test.each([
    "https://evil.test",
    "//evil.test",
    "/\\evil.test",
    "\\\\evil.test",
    "/\t/evil.test",
    "/.//evil.test",
    "/events/..//evil.test",
    "/%2F/evil.test",
    "/%5Cevil.test",
    "///evil.test",
    "/events",
    "/events?to=//evil.test",
    "/events#//evil.test",
  ])("is at this site, whatever next says: %j", (next) => {
    expect(reached(safeNext(next)).origin).toBe("https://postfly.example.test")
  })

  test.each([
    "/events",
    "/events/view?id=0193a6b2-7c1e-7000-8000-000000000001",
    "/events?source=a&state=FAILED&q=order 17",
    "/settings#api-keys",
    "/events?q=a%26b=c",
    "/events?q=ä+ö",
  ])("is where the visitor was sent away from: %s", (current) => {
    const next = reached(signInPath(current)).searchParams.get("next")

    expect(reached(safeNext(next)).href).toBe(reached(current).href)
  })
})

describe("the sign-in page", () => {
  test("keeps a visitor who is not signed in", () => {
    expect(signInRedirect(signedOut, "/sources")).toBe(null)
  })

  test("sends the admin who is signed in on to where they were going", () => {
    expect(signInRedirect(signedIn, "/sources")).toBe("/sources")
  })

  test("sends the admin who is signed in to the dashboard, if nothing says where", () => {
    expect(signInRedirect(signedIn, null)).toBe("/dashboard")
  })

  test("sends the admin who is signed in nowhere else", () => {
    expect(signInRedirect(signedIn, "https://evil.test")).toBe("/dashboard")
  })

  test("sends everybody to the setup while there is no admin", () => {
    expect(signInRedirect(noAdminYet, "/sources")).toBe("/setup")
  })

  test("sends to the setup even if a sign-in is still there", () => {
    expect(signInRedirect({ setupRequired: true, user: ADMIN }, "/sources")).toBe("/setup")
  })
})

describe("the setup page", () => {
  test("keeps a visitor while there is no admin", () => {
    expect(setupRedirect(noAdminYet)).toBe(null)
  })

  test("sends a visitor to the sign-in page once there is an admin", () => {
    expect(setupRedirect(signedOut)).toBe("/login")
  })

  test("sends the admin who is signed in to the sign-in page, which sends them on", () => {
    expect(setupRedirect(signedIn)).toBe("/login")
    expect(signInRedirect(signedIn, null)).toBe("/dashboard")
  })
})
