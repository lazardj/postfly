import { readdirSync, readFileSync } from "node:fs"

import { describe, expect, test } from "vitest"

/** The web app, and the folder with the logo files as the maintainer made them. */
const WEB = new URL("../", import.meta.url)
const BRAND = new URL("../../../brand/", import.meta.url)
const SERVED = new URL("public/brand/", WEB)

/** The colors of the bird: the back wing, the body, the front wing and the eye. */
const BIRD = ["#FDBA74", "#F97316", "#EA580C", "#FFFFFF"]
const WORDMARK_ON_LIGHT = "#1C1917"
const WORDMARK_ON_DARK = "#FAFAF9"

const bytes = (folder: URL, file: string) => readFileSync(new URL(file, folder))
const text = (folder: URL, file: string) => readFileSync(new URL(file, folder), "utf8")
/** Without what the system puts into a folder by itself, such as `.DS_Store`. */
const filesOf = (folder: URL) =>
  readdirSync(folder)
    .filter((name) => !name.startsWith("."))
    .sort()
const fillsOf = (svg: string) => [...svg.matchAll(/fill="(#[0-9A-Fa-f]{6})"/g)].map((m) => m[1])

describe("the logo files in brand/", () => {
  test("are the two logos, one mark for both themes, and the icons", () => {
    expect(filesOf(BRAND)).toEqual([
      "apple-icon.png",
      "favicon.ico",
      "postfly-app-icon-512.png",
      "postfly-app-icon.svg",
      "postfly-logo-dark.svg",
      "postfly-logo-light.svg",
      "postfly-mark.svg",
    ])
  })

  test("show the bird in the same colors on a light and on a dark background", () => {
    const onLight = text(BRAND, "postfly-logo-light.svg")
    const onDark = text(BRAND, "postfly-logo-dark.svg")

    expect(fillsOf(text(BRAND, "postfly-mark.svg"))).toEqual(BIRD)
    expect(fillsOf(onLight)).toEqual([...BIRD, WORDMARK_ON_LIGHT])
    expect(fillsOf(onDark)).toEqual([...BIRD, WORDMARK_ON_DARK])
    // The color of the wordmark is all that tells the two logos apart.
    expect(onDark).toBe(
      onLight.replace(`fill="${WORDMARK_ON_LIGHT}"`, `fill="${WORDMARK_ON_DARK}"`)
    )
  })

  // A drawing program can sign its name into a file that it writes (content credentials,
  // C2PA). The files here are handed on without that.
  test("carry no note of the program that wrote them", () => {
    for (const file of filesOf(BRAND)) {
      const content = bytes(BRAND, file).toString("latin1")

      expect(content, file).not.toMatch(/c2pa|<metadata/i)
    }
  })
})

describe("the web app", () => {
  test("serves the logos and the mark of brand/ byte for byte", () => {
    const served = filesOf(SERVED)

    expect(served).toEqual(["postfly-logo-dark.svg", "postfly-logo-light.svg", "postfly-mark.svg"])
    for (const file of served) {
      expect(bytes(SERVED, file).equals(bytes(BRAND, file)), file).toBe(true)
    }
  })

  test("has the mark and the icons of brand/ as its own icons", () => {
    const icons = {
      "icon.svg": "postfly-mark.svg",
      "favicon.ico": "favicon.ico",
      "apple-icon.png": "apple-icon.png",
    }

    for (const [icon, source] of Object.entries(icons)) {
      expect(bytes(new URL("app/", WEB), icon).equals(bytes(BRAND, source)), icon).toBe(true)
    }
  })

  test("shows the logo for the light theme and the one for the dark theme", () => {
    const component = text(WEB, "components/logo.tsx")
    const shown = [...component.matchAll(/<img\s+src="\/brand\/([^"]+)"[^>]*>/g)]

    expect(shown.map((image) => image[1])).toEqual([
      "postfly-logo-light.svg",
      "postfly-logo-dark.svg",
    ])
    expect(filesOf(SERVED)).toEqual(expect.arrayContaining(shown.map((image) => image[1])))
    // Each is hidden where the other one is shown.
    expect(shown[0]?.[0]).toContain("dark:hidden")
    expect(shown[1]?.[0]).toMatch(/"hidden [^"]*dark:block/)
  })
})
