import { describe, expect, test } from "vitest"

import { redirectFor, signInPath, type Session } from "./guard"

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
