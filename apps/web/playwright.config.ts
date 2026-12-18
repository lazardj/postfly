import { fileURLToPath } from "node:url"

import { defineConfig, devices } from "@playwright/test"

/**
 * The end-to-end tests drive a browser against a whole Postfly: the web app as it is exported,
 * served by the backend, with a PostgreSQL that is thrown away afterwards.
 *
 * `pnpm --filter web e2e` builds the export and runs them. The backend needs JDK 25 and Docker,
 * like its own tests. It gets a port that a Postfly in development does not have.
 */
const PORT = 18080
const ADDRESS = `http://127.0.0.1:${PORT}`
const EXPORT = fileURLToPath(new URL("./out/", import.meta.url))
const BACKEND = fileURLToPath(new URL("../../backend/", import.meta.url))

export default defineConfig({
  testDir: "./e2e",
  outputDir: "./e2e/.results",
  // One Postfly with one admin for all tests, so they run one after the other.
  fullyParallel: false,
  workers: 1,
  forbidOnly: true,
  reporter: [["list"], ["html", { open: "never", outputFolder: "e2e/.report" }]],
  use: {
    baseURL: ADDRESS,
    trace: "retain-on-failure",
  },
  projects: [
    // Creates the admin of the new instance. Every other test signs in as that admin.
    { name: "setup", testMatch: /.*\.setup\.ts/ },
    {
      name: "chromium",
      use: { ...devices["Desktop Chrome"] },
      dependencies: ["setup"],
    },
  ],
  webServer: {
    // A PostgreSQL in a container of its own and a fixed test key: nothing to set up, and
    // nothing left when it stops.
    command: "./mvnw --batch-mode --no-transfer-progress spring-boot:test-run",
    cwd: BACKEND,
    env: {
      SERVER_PORT: String(PORT),
      POSTFLY_PUBLIC_URL: ADDRESS,
      // The export of this checkout, in the place of the one that an image has in its jar.
      SPRING_WEB_RESOURCES_STATIC_LOCATIONS: `file:${EXPORT}`,
    },
    url: `${ADDRESS}/actuator/health`,
    // Never a Postfly that is already there: the tests create the first admin.
    reuseExistingServer: false,
    timeout: 300_000,
    gracefulShutdown: { signal: "SIGTERM", timeout: 30_000 },
  },
})
