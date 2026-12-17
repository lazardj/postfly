import { nextJsConfig } from "@workspace/eslint-config/next-js"

/** @type {import("eslint").Linter.Config[]} */
export default [
  ...nextJsConfig,
  {
    // What a run of the end-to-end tests leaves: traces, and a report with scripts of its own.
    ignores: ["e2e/.results/**", "e2e/.report/**"],
  },
  {
    rules: {
      // The app is a static export with `images.unoptimized`, so `next/image` has nothing to
      // optimize and a plain <img> costs nothing.
      "@next/next/no-img-element": "off",
    },
  },
]
