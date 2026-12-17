import { defineConfig } from "vitest/config"

export default defineConfig({
  test: {
    // No test needs a page yet. What one takes from a browser, such as its cookies, it stubs.
    environment: "node",
    include: ["{app,components,hooks,lib}/**/*.test.{ts,tsx}"],
  },
})
