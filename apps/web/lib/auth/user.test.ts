import { describe, expect, test } from "vitest"

import { initialsOf } from "./user"

describe("the initials of a user", () => {
  test.each([
    ["jane.doe@example.test", "JD"],
    ["jane_doe@example.test", "JD"],
    ["jane-doe@example.test", "JD"],
    ["jane.van.doe@example.test", "JV"],
    ["admin@example.test", "AD"],
    ["a@example.test", "A"],
    ["Jane.Doe@example.test", "JD"],
    ["jane+postfly@example.test", "JP"],
    ["4ops@example.test", "4O"],
    ["élodie.durand@example.test", "ÉD"],
    [".jane@example.test", "JA"],
  ])("of %s are %s", (email, initials) => {
    expect(initialsOf(email)).toBe(initials)
  })

  test.each(["", "@example.test", "...@example.test"])(
    "are a question mark where %j has no name",
    (email) => {
      expect(initialsOf(email)).toBe("?")
    }
  )

  test("never take a letter of the domain", () => {
    expect(initialsOf("a@zebra.test")).toBe("A")
  })
})
