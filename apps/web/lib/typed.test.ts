import { describe, expect, test } from "vitest"

import { decimalOr, numberIn, numberOr } from "./typed"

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

describe("a number with a part after the point", () => {
  test.each([
    ["0.2", 0.2],
    [" 0.2 ", 0.2],
    [".5", 0.5],
    ["5.", 5],
    ["1000", 1000],
    ["1000.0", 1000],
    ["1e3", 1000],
    ["2.5E-1", 0.25],
    ["-2", -2],
    ["0", 0],
  ])("is the number that was typed: %j", (typed, number) => {
    expect(numberIn(typed)).toBe(number)
    expect(decimalOr(typed)).toBe(number)
  })

  test.each(["", " ", "five", "1 000", "0x10", "1,5", "+5", "1e", "-", ".", "1e999", "Infinity"])(
    "is none, and goes as it was typed: %j",
    (typed) => {
      expect(numberIn(typed)).toBeUndefined()
      expect(decimalOr(typed)).toBe(typed)
    }
  )
})
