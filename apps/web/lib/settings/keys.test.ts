import { describe, expect, test } from "vitest"

import { type ApiKey, headerOf, isRevoked, revokedMessage, startOf } from "./keys"

const key: ApiKey = {
  id: "019b1f6c-9d3e-7a10-b2c4-5d6e7f8091a2",
  name: "deploy script",
  prefix: "pf_Hx4pWq7d",
  createdAt: "2026-03-01T09:00:00Z",
  lastUsedAt: null,
  revokedAt: null,
}

describe("an API key", () => {
  test("is revoked once the API says when", () => {
    expect(isRevoked(key)).toBe(false)
    expect(isRevoked({ ...key, revokedAt: "2026-03-02T09:00:00Z" })).toBe(true)
  })

  test("is shown by its start, which goes on", () => {
    expect(startOf(key)).toBe("pf_Hx4pWq7d…")
  })

  test("goes in the header of the requests of a program", () => {
    expect(headerOf("pf_secret")).toBe("Authorization: Bearer pf_secret")
  })

  test("is called by its name when it is revoked", () => {
    expect(revokedMessage(key)).toBe("deploy script is revoked.")
  })
})
