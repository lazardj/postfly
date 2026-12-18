import { existsSync, readdirSync, readFileSync, statSync } from "node:fs"

import { describe, expect, test } from "vitest"

const WEB = new URL("../", import.meta.url)
const FOLDERS = ["app/", "components/", "hooks/", "lib/"]

/** Every source file below a folder of the web app, tests left out. */
function sourcesIn(folder: URL): URL[] {
  return readdirSync(folder).flatMap((name) => {
    const entry = new URL(name, folder)
    if (statSync(entry).isDirectory()) {
      return sourcesIn(new URL(`${name}/`, folder))
    }
    return /\.tsx?$/.test(name) && !/\.test\.tsx?$/.test(name) ? [entry] : []
  })
}

const sources = FOLDERS.flatMap((folder) => sourcesIn(new URL(folder, WEB)))

/**
 * What the shadcn blocks `sidebar-07` and `login-01` come with to show themselves: teams, a
 * user, projects, the pages of a product that is not Postfly.
 */
const SAMPLES = [
  "Acme",
  "Evil Corp",
  "m@example.com",
  "/avatars/",
  "Playground",
  "Build Your Application",
  "Data Fetching",
  "Upgrade to Pro",
  "Billing",
  "Notifications",
  "Design Engineering",
  "Sales & Marketing",
  "Travel",
  "Enterprise",
  "Startup",
  "This is sample data",
  "Login with Google",
  "Sign up",
  "Forgot your password",
]

describe("the shadcn blocks", () => {
  test("left source files to look at", () => {
    expect(sources.length).toBeGreaterThan(10)
  })

  test.each(SAMPLES)("left no %j in the code", (sample) => {
    const found = sources
      .filter((file) => readFileSync(file, "utf8").includes(sample))
      .map((file) => file.pathname.slice(WEB.pathname.length))

    expect(found).toEqual([])
  })

  test.each([
    "components/team-switcher.tsx",
    "components/nav-projects.tsx",
    "app/dashboard/page.tsx",
    "app/login/page.tsx",
  ])("left no %s", (file) => {
    expect(existsSync(new URL(file, WEB))).toBe(false)
  })

  test("left no component that the app does not use", () => {
    const all = sources.map((file) => readFileSync(file, "utf8")).join("\n")
    for (const name of ["TeamSwitcher", "NavProjects", "AvatarImage"]) {
      expect(all, name).not.toContain(name)
    }
  })
})
