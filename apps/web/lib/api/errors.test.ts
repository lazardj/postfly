import { describe, expect, test } from "vitest"

import { apiProblem, fieldOf, isSignedOut, messageOf, UNREACHABLE } from "./errors"

const refused = (code: string, message = "The name is taken.") => ({
  error: { code, message, details: {} },
})

describe("the error of the API", () => {
  test("is what the answer has under error", () => {
    expect(apiProblem(refused("conflict"))).toEqual({
      code: "conflict",
      message: "The name is taken.",
      details: {},
    })
  })

  test.each([
    ["a failed request", new TypeError("Failed to fetch")],
    ["the page of a proxy", "<html>502 Bad Gateway</html>"],
    ["nothing", undefined],
    ["null", null],
    ["an empty answer", {}],
    ["an error that is a text", { error: "Bad Gateway" }],
    ["an error that is null", { error: null }],
    ["an error without a message", { error: { code: "conflict" } }],
    ["an error without a code", { error: { message: "The name is taken." } }],
    ["an error whose code is a number", { error: { code: 409, message: "The name is taken." } }],
  ])("is not in %s", (_, error) => {
    expect(apiProblem(error)).toBe(undefined)
  })
})

describe("signed out", () => {
  test("is what the API calls unauthenticated", () => {
    expect(isSignedOut(refused("unauthenticated"))).toBe(true)
  })

  test.each(["invalid_credentials", "invalid_api_key", "forbidden", "not_found"])(
    "is not %s",
    (code) => {
      expect(isSignedOut(refused(code))).toBe(false)
    }
  )

  test("is not a request that got no answer", () => {
    expect(isSignedOut(new TypeError("Failed to fetch"))).toBe(false)
  })
})

describe("the message for a failed request", () => {
  test("is that of the API", () => {
    expect(messageOf(refused("conflict", "The slug is taken."))).toBe("The slug is taken.")
  })

  test.each([
    ["a failed request", new TypeError("Failed to fetch")],
    ["the page of a proxy", "<html>502 Bad Gateway</html>"],
    ["nothing", undefined],
  ])("says that Postfly could not be reached for %s", (_, error) => {
    expect(messageOf(error)).toBe(UNREACHABLE)
  })

  test("never repeats what an error outside the API said", () => {
    expect(messageOf(new Error("connect ECONNREFUSED 10.0.0.7:8080"))).toBe(UNREACHABLE)
  })
})

describe("the field that the API refused", () => {
  test("is the one that the details name", () => {
    const error = {
      error: {
        code: "invalid_input",
        message: "Enter a password.",
        details: { field: "password" },
      },
    }

    expect(fieldOf(error)).toBe("password")
  })

  test.each([
    ["a refusal that is about no field", refused("setup_done")],
    ["a field that is no text", { error: { code: "a", message: "b", details: { field: 7 } } }],
    ["a refusal without details", { error: { code: "a", message: "b" } }],
    ["a request that got no answer", new TypeError("Failed to fetch")],
    ["nothing", undefined],
  ])("is none for %s", (_, error) => {
    expect(fieldOf(error)).toBe(undefined)
  })
})
