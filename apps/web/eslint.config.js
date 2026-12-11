import { nextJsConfig } from "@workspace/eslint-config/next-js"

/** @type {import("eslint").Linter.Config[]} */
export default [
  ...nextJsConfig,
  {
    rules: {
      // The app is a static export with `images.unoptimized`, so `next/image` has nothing to
      // optimize and a plain <img> costs nothing.
      "@next/next/no-img-element": "off",
    },
  },
]
