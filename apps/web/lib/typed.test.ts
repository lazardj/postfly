import { describe, expect, test } from "vitest"

import { numberOr } from "./typed"

describe("a number that was typed", () => {
  test.each([
    ["60", 60],
    [" 60 ", 60],
    ["0", 0],
    ["-5", -5],
    ["007", 7],
    ["999999999999999", 999_999_999_999_999],
  ])("is a number if it is a whole one: %j", (typed, number) => {
    expect(numberOr(typed)).toBe(number)
  })

  test.each(["", " ", "soon", "1.5", "1e3", "0x10", "1 000", "12345678901234567890", "+5"])(
    "is sent as it was typed otherwise, for the API to refuse: %j",
    (typed) => {
      expect(numberOr(typed)).toBe(typed)
    }
  )
})
