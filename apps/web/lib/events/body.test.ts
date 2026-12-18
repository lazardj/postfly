import { readFileSync } from "node:fs"

import { describe, expect, test } from "vitest"

import { bodyUrl, bodyView, SHOWN_BODY_LIMIT } from "./body"

const bytesOf = (text: string) => new TextEncoder().encode(text).buffer as ArrayBuffer
const bytes = (...values: number[]) => new Uint8Array(values).buffer as ArrayBuffer

describe("what the page shows of a body", () => {
  test("is nothing for a body of no bytes", () => {
    expect(bodyView(bytes())).toEqual({ kind: "empty" })
  })

  test("is the text, and the text laid out, for JSON", () => {
    expect(bodyView(bytesOf('{"a":1}'))).toEqual({
      kind: "text",
      text: '{"a":1}',
      pretty: '{\n  "a": 1\n}',
    })
  })

  test("is the text alone for a text that is no JSON", () => {
    expect(bodyView(bytesOf("a=1&b=2"))).toEqual({ kind: "text", text: "a=1&b=2", pretty: null })
  })

  test("is the text with its lines, its tabs and every letter", () => {
    const text = "first\r\nsecond\tend\n¡señor! 日本語 🙂"

    expect(bodyView(bytesOf(text))).toEqual({ kind: "text", text, pretty: null })
  })

  test("is the markup as a text, for a body that is a page", () => {
    const text = "<script>alert(1)</script>"

    expect(bodyView(bytesOf(text))).toEqual({ kind: "text", text, pretty: null })
  })

  test.each([
    ["bytes that are no UTF-8", bytes(0xff, 0xfe, 0x41)],
    ["a letter that is cut off", bytes(0x41, 0xe6, 0x97)],
    ["a NUL among letters", bytes(0x41, 0x00, 0x42)],
    ["the start of a PNG", bytes(0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)],
    ["a control character", bytes(0x41, 0x1b, 0x5b)],
  ])("is no text for %s", (_, body) => {
    expect(bodyView(body)).toEqual({ kind: "binary" })
  })

  test("is shown up to the size of the largest webhook that Postfly takes by itself", () => {
    const settings = readFileSync(
      new URL("../../../../backend/src/main/resources/application.yml", import.meta.url),
      "utf8"
    )
    const largest = /max-body-bytes: \$\{POSTFLY_INGEST_MAX_BODY_BYTES:(\d+)\}/.exec(settings)

    expect(Number(largest?.[1])).toBe(SHOWN_BODY_LIMIT)
  })
})

describe("the address of the body of an event", () => {
  const document = JSON.parse(
    readFileSync(new URL("../api/openapi.json", import.meta.url), "utf8")
  ) as { paths: Record<string, unknown> }

  test("is the one that the API has for it", () => {
    const id = "0193a6b2-7c1e-7000-8000-1a2b3c4d5e6f"

    expect(bodyUrl(id)).toBe(`/api/events/${id}/body`)
    expect(document.paths).toHaveProperty(["/api/events/{id}/body", "get"])
  })

  test("has an id that is none as one part of the path", () => {
    expect(bodyUrl("../../auth/logout?x=1#y")).toBe(
      "/api/events/..%2F..%2Fauth%2Flogout%3Fx%3D1%23y/body"
    )
  })
})
