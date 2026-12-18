import { describe, expect, test } from "vitest"

import { prettyJson } from "./json"

describe("a JSON text laid out for reading", () => {
  test("has a line for every member and every element", () => {
    expect(prettyJson('{"type":"order","items":[1,2],"paid":true}')).toBe(
      [
        "{",
        '  "type": "order",',
        '  "items": [',
        "    1,",
        "    2",
        "  ],",
        '  "paid": true',
        "}",
      ].join("\n")
    )
  })

  test("is two spaces deeper for every level", () => {
    expect(prettyJson('{"a":{"b":{"c":null}}}')).toBe(
      ["{", '  "a": {', '    "b": {', '      "c": null', "    }", "  }", "}"].join("\n")
    )
  })

  test("keeps what has nothing in it in its line", () => {
    expect(prettyJson('{"none":{},"empty":[ ],"deep":[[]]}')).toBe(
      ["{", '  "none": {},', '  "empty": [],', '  "deep": [', "    []", "  ]", "}"].join("\n")
    )
    expect(prettyJson("{}")).toBe("{}")
    expect(prettyJson(" [ \n ] ")).toBe("[]")
  })

  test("is the same for a text that is laid out already, however", () => {
    const pretty = ["{", '  "a": [', "    1,", '    "two"', "  ]", "}"].join("\n")

    expect(prettyJson(pretty)).toBe(pretty)
    expect(prettyJson('{\r\n\t"a" :\t[ 1 ,"two" ]\r\n}\n')).toBe(pretty)
  })

  test("keeps every number as it was sent", () => {
    // A parser would make 12345678901234567000, 1, 100000 and 0 of these.
    const sent = '{"id":12345678901234567890,"price":1.0,"big":1e5,"zero":-0,"part":0.10}'

    expect(prettyJson(sent)).toBe(
      [
        "{",
        '  "id": 12345678901234567890,',
        '  "price": 1.0,',
        '  "big": 1e5,',
        '  "zero": -0,',
        '  "part": 0.10',
        "}",
      ].join("\n")
    )
  })

  test("keeps two members with one name", () => {
    expect(prettyJson('{"a":1,"a":2}')).toBe(["{", '  "a": 1,', '  "a": 2', "}"].join("\n"))
  })

  test("keeps every string as it was sent, with what is escaped in it", () => {
    const sent = String.raw`{"quote":"say \"hi\"","slash":"a\\","tab":"a\tb","é":"é"}`

    expect(prettyJson(sent)).toBe(
      [
        "{",
        String.raw`  "quote": "say \"hi\"",`,
        String.raw`  "slash": "a\\",`,
        String.raw`  "tab": "a\tb",`,
        '  "é": "é"',
        "}",
      ].join("\n")
    )
  })

  test("does not write out what a string has escaped", () => {
    // A parser reads these as "é" and "a/b", and would write them like that.
    const sent = String.raw`{"e":"\u00e9","path":"a\/b"}`

    expect(prettyJson(sent)).toBe(
      ["{", String.raw`  "e": "\u00e9",`, String.raw`  "path": "a\/b"`, "}"].join("\n")
    )
  })

  test("leaves what looks like JSON inside a string alone", () => {
    const sent = '{"note":"a, b: {c} [d]  e","json":"{\\"x\\":[1,2]}"}'

    expect(prettyJson(sent)).toBe(
      ["{", '  "note": "a, b: {c} [d]  e",', '  "json": "{\\"x\\":[1,2]}"', "}"].join("\n")
    )
  })

  test.each(['"only a string"', "42", "-1.5e-3", "true", "false", "null"])(
    "is %s itself for a text that is one value",
    (value) => {
      expect(prettyJson(value)).toBe(value)
      expect(prettyJson(`  ${value}\n`)).toBe(value)
    }
  )

  test("reads again as what the text read as", () => {
    const sent = '{"a":[1,{"b":[true,false,null,"x"]},[]],"c":{"d":{}},"e":"f"}'

    expect(JSON.parse(prettyJson(sent) ?? "")).toEqual(JSON.parse(sent))
  })

  test.each([
    ["nothing", ""],
    ["spaces", "  \n"],
    ["words", "hello"],
    ["a form", "a=1&b=2"],
    ["a name without quotes", "{a:1}"],
    ["a comma too many", "[1,2,]"],
    ["an object that does not end", '{"a":1'],
    ["two values", "{} {}"],
    ["a string in single quotes", "{'a':1}"],
    ["no number", "NaN"],
    ["XML", "<order><id>1</id></order>"],
  ])("is nothing for %s, which is not JSON", (_, text) => {
    expect(prettyJson(text)).toBe(null)
  })

  test("copes with a text of a megabyte", () => {
    const sent = JSON.stringify(Array.from({ length: 40_000 }, (_, n) => ({ n, text: "x" })))

    expect(sent.length).toBeGreaterThan(900_000)
    expect(JSON.parse(prettyJson(sent) ?? "")).toHaveLength(40_000)
  })
})
