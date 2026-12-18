import { readdirSync, readFileSync, statSync } from "node:fs"

import { describe, expect, test } from "vitest"

const WEB = new URL("../", import.meta.url)
const APP = new URL("app/", WEB)

/** Every file below a folder, as a path from the folder. */
function filesIn(folder: URL, prefix = ""): string[] {
  return readdirSync(folder).flatMap((name) => {
    const entry = new URL(name, folder)
    return statSync(entry).isDirectory()
      ? filesIn(new URL(`${name}/`, folder), `${prefix}${name}/`)
      : [`${prefix}${name}`]
  })
}

const files = filesIn(APP)
const sources = files.filter((file) => /\.tsx?$/.test(file))

/**
 * Spring Boot serves the app as files. Whatever needs a server of Next.js would be missing
 * there without a word, so none of it is in the app.
 */
describe("the app is a static export", () => {
  test("is built as one", () => {
    expect(readFileSync(new URL("next.config.ts", WEB), "utf8")).toContain('output: "export"')
  })

  test("has pages to look at", () => {
    expect(files.filter((file) => /(^|\/)page\.tsx$/.test(file)).length).toBeGreaterThan(5)
  })

  test("has no dynamic route segment", () => {
    expect(files.filter((file) => file.includes("["))).toEqual([])
  })

  test("has no route handler", () => {
    expect(files.filter((file) => /(^|\/)route\.[jt]sx?$/.test(file))).toEqual([])
  })

  test("has no middleware and no proxy", () => {
    const beside = readdirSync(WEB).filter((name) => /^(middleware|proxy)\.[jt]sx?$/.test(name))

    expect(beside).toEqual([])
  })

  test("has no server action", () => {
    const withActions = sources.filter((file) =>
      /^\s*["']use server["']/m.test(readFileSync(new URL(file, APP), "utf8"))
    )

    expect(withActions).toEqual([])
  })

  test.each(["cookies", "headers", "draftMode"])("asks no server for %s", (name) => {
    const asking = sources.filter((file) =>
      new RegExp(`import \\{[^}]*\\b${name}\\b[^}]*\\} from "next/headers"`).test(
        readFileSync(new URL(file, APP), "utf8")
      )
    )

    expect(asking).toEqual([])
  })

  test("has no page in two places", () => {
    // A folder in brackets is no part of the address, so two groups can claim one address.
    const addresses = files
      .filter((file) => /(^|\/)page\.tsx$/.test(file))
      .map((file) => "/" + file.replace(/\(.*?\)\//g, "").replace(/\/?page\.tsx$/, ""))

    expect(new Set(addresses).size).toBe(addresses.length)
  })
})
