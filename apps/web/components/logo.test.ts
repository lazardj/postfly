import { readdirSync, readFileSync } from "node:fs"
import { inflateSync } from "node:zlib"

import { describe, expect, test } from "vitest"

/** The web app, and the folder with the logo files as the maintainer made them. */
const WEB = new URL("../", import.meta.url)
const BRAND = new URL("../../../brand/", import.meta.url)
const SERVED = new URL("public/brand/", WEB)

/** The colors of the bird: the back wing, the body, the front wing and the eye. */
const BIRD = ["#FDBA74", "#F97316", "#EA580C", "#FFFFFF"]
const WORDMARK_ON_LIGHT = "#1C1917"
const WORDMARK_ON_DARK = "#FAFAF9"
/** The square that the app icon and the Apple icon put behind the bird. */
const SQUARE = "#1C1917"

type Place = [x: number, y: number]
/**
 * A place in each shape of the bird, away from its edges and from the shapes that lie over it,
 * in the coordinates of the drawing. In the order of `BIRD`.
 */
const PLACES: Place[] = [
  [42, 40],
  [62, 67],
  [66, 30],
  [96, 49],
]
/** The pixel of a place. The drawing is 112 wide and 112 high, and starts at (5, -12). */
const pixelOf = (size: number, [x, y]: Place): Place => [
  Math.floor(((x - 5) / 112) * size),
  Math.floor(((y + 12) / 112) * size),
]

const bytes = (folder: URL, file: string) => readFileSync(new URL(file, folder))
const text = (folder: URL, file: string) => readFileSync(new URL(file, folder), "utf8")
/** Without what the system puts into a folder by itself, such as `.DS_Store`. */
const filesOf = (folder: URL) =>
  readdirSync(folder)
    .filter((name) => !name.startsWith("."))
    .sort()
const fillsOf = (svg: string) => [...svg.matchAll(/fill="(#[0-9A-Fa-f]{6})"/g)].map((m) => m[1])

describe("the logo files in brand/", () => {
  test("are the two logos, one mark for both themes, the icons and the avatar", () => {
    expect(filesOf(BRAND)).toEqual([
      "apple-icon.png",
      "favicon.ico",
      "postfly-app-icon-512.png",
      "postfly-app-icon.svg",
      "postfly-avatar-1024.png",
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

  test("show that bird in the app icon, on a dark square", () => {
    const icon = text(BRAND, "postfly-app-icon.svg")
    const shapesOf = (svg: string) => svg.match(/<(?:path|circle)[^>]*\/>/g)

    expect(shapesOf(icon)).toEqual(shapesOf(text(BRAND, "postfly-mark.svg")))
    expect(fillsOf(icon)).toEqual([SQUARE, ...BIRD])
  })

  // The pictures are made of the app icon: one as it is drawn, one for the home screen of a
  // phone, which cuts the corners itself and shows black where a picture is transparent, and
  // one for the picture of the organization on GitHub, which a site cuts to a shape of its own.
  test("show that bird in the pictures of the app icon", () => {
    const inTheIcon = placesIn(text(BRAND, "postfly-app-icon.svg"))
    const appIcon = png(bytes(BRAND, "postfly-app-icon-512.png"))
    const appleIcon = png(bytes(BRAND, "apple-icon.png"))
    const avatar = png(bytes(BRAND, "postfly-avatar-1024.png"))

    expect([appIcon.size, appleIcon.size, avatar.size]).toEqual([512, 180, 1024])
    for (const picture of [appIcon, appleIcon, avatar]) {
      const seen = PLACES.map((place) => picture.at(...pixelOf(picture.size, inTheIcon(place))))

      expect(seen).toEqual(BIRD)
      expect(picture.at(...pixelOf(picture.size, [61, -4]))).toBe(SQUARE)
    }
    expect(appIcon.at(0, 0)).toBe("transparent")
    for (const square of [appleIcon, avatar]) {
      const last = square.size - 1

      expect([
        square.at(0, 0),
        square.at(last, 0),
        square.at(0, last),
        square.at(last, last),
      ]).toEqual([SQUARE, SQUARE, SQUARE, SQUARE])
    }
  })

  test("show that bird in the favicon", () => {
    const sizes = ico(bytes(BRAND, "favicon.ico"))
    const largest = sizes.at(-1)!
    const [backWing, body, frontWing, eye] = PLACES.map((place) =>
      largest.at(...pixelOf(largest.size, place))
    )

    expect(sizes.map((picture) => picture.size)).toEqual([16, 32, 48])
    expect([backWing, body, frontWing]).toEqual(BIRD.slice(0, 3))
    // The eye is about a pixel wide here, so its white is mixed with the orange around it.
    expect(eye).toMatch(/^#F[0-9A-F][D-F][0-9A-F][D-F][0-9A-F]$/)
    expect(largest.at(0, 0)).toBe("transparent")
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
      "postfly-mark.svg",
    ])
    expect(filesOf(SERVED)).toEqual(expect.arrayContaining(shown.map((image) => image[1])))
    // Each is hidden where the other one is shown.
    expect(shown[0]?.[0]).toContain("dark:hidden")
    expect(shown[1]?.[0]).toMatch(/"hidden [^"]*dark:block/)
  })

  test("shows one mark, whatever the theme", () => {
    const component = text(WEB, "components/logo.tsx")
    const mark = /<img\s+src="\/brand\/postfly-mark\.svg"[^>]*>/.exec(component)?.[0]

    expect(mark).toBeDefined()
    expect(mark).not.toContain("dark:")
  })

  test("names every picture of the logo for who cannot see it", () => {
    const component = text(WEB, "components/logo.tsx")
    const shown = [...component.matchAll(/<img\s[^>]*>/g)].map((image) => image[0])

    expect(shown).toHaveLength(3)
    for (const image of shown) {
      expect(image).toContain('alt="Postfly"')
    }
  })
})

/** The app icon draws the bird smaller, around the middle of its square. */
function placesIn(icon: string) {
  const smaller = /transform="translate\(61 44\) scale\((0\.\d+)\) translate\(-61 -44\)"/.exec(icon)
  expect(smaller, "how the app icon places the bird").not.toBeNull()
  const scale = Number(smaller?.[1])

  return ([x, y]: Place): Place => [61 + scale * (x - 61), 44 + scale * (y - 44)]
}

const colorOf = (red: number, green: number, blue: number, alpha: number) =>
  alpha === 0 ? "transparent" : "#" + Buffer.from([red, green, blue]).toString("hex").toUpperCase()

/**
 * The pixels of a PNG file of the kind that brand/ has: 8 bits for each of red, green and blue,
 * with or without transparency.
 */
function png(file: Buffer) {
  let width = 0
  let channels = 0
  const packed: Buffer[] = []
  for (let at = 8; at < file.length;) {
    const length = file.readUInt32BE(at)
    const kind = file.toString("latin1", at + 4, at + 8)
    const chunk = file.subarray(at + 8, at + 8 + length)
    if (kind === "IHDR") {
      width = chunk.readUInt32BE(0)
      channels = { 2: 3, 6: 4 }[chunk.readUInt8(9)] ?? 0
      expect(channels, "red, green and blue, with or without transparency").not.toBe(0)
      expect([chunk.readUInt8(8), chunk.readUInt8(12)], "8 bits, line after line").toEqual([8, 0])
    } else if (kind === "IDAT") {
      packed.push(chunk)
    }
    at += length + 12
  }
  // Each line says how it is stored: as it is, or as what it adds to its neighbors.
  const lines = inflateSync(Buffer.concat(packed))
  const line = width * channels
  const pixels = Buffer.alloc((lines.length / (line + 1)) * line)
  for (let i = 0; i < pixels.length; i++) {
    const y = Math.floor(i / line)
    const left = i % line >= channels ? pixels.readUInt8(i - channels) : 0
    const up = y > 0 ? pixels.readUInt8(i - line) : 0
    const upLeft = y > 0 && i % line >= channels ? pixels.readUInt8(i - line - channels) : 0
    const nearest = [left, up, upLeft].reduce((best, value) =>
      Math.abs(left + up - upLeft - value) < Math.abs(left + up - upLeft - best) ? value : best
    )
    const added = [0, left, up, (left + up) >> 1, nearest][lines.readUInt8(y * (line + 1))] ?? 0
    pixels.writeUInt8((lines.readUInt8(i + y + 1) + added) & 255, i)
  }

  return {
    size: width,
    at(x: number, y: number) {
      const pixel = pixels.subarray((y * width + x) * channels)
      const alpha = channels === 4 ? pixel.readUInt8(3) : 255
      return colorOf(pixel.readUInt8(0), pixel.readUInt8(1), pixel.readUInt8(2), alpha)
    },
  }
}

/**
 * The pictures of an ICO file of the kind that brand/ has: each a bitmap with transparency,
 * its last line first, and blue before green and red.
 */
function ico(file: Buffer) {
  return Array.from({ length: file.readUInt16LE(4) }, (_, entry) => {
    const size = file.readUInt8(6 + 16 * entry)
    const start = file.readUInt32LE(6 + 16 * entry + 12)
    const pixels = file.subarray(start + file.readUInt32LE(start))
    expect(file.readUInt16LE(start + 14), "bits of a pixel").toBe(32)

    return {
      size,
      at(x: number, y: number) {
        const pixel = pixels.subarray(((size - 1 - y) * size + x) * 4)
        return colorOf(
          pixel.readUInt8(2),
          pixel.readUInt8(1),
          pixel.readUInt8(0),
          pixel.readUInt8(3)
        )
      },
    }
  })
}
