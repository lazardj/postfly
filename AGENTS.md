# Postfly

## Code style

- **Maximum 100 characters per line** in every hand-written file: code, config and Markdown.
- Prettier enforces this in the web workspace (`printWidth: 100` in `.prettierrc`). Run
  `pnpm format` before committing, and after adding shadcn components with the CLI.
- Spotless enforces it for Java in `backend/` (google-java-format, AOSP style: 4-space indent).
  `./mvnw verify` fails on unformatted code; `./mvnw spotless:apply` fixes it.
- Exceptions: lines that cannot be broken (URLs, long Tailwind class strings, Markdown table
  rows) and generated or tool-managed content (lockfiles, generated API clients, the Next.js
  block below).

<!-- BEGIN:nextjs-agent-rules -->

# This is NOT the Next.js you know

This version has breaking changes — APIs, conventions, and file structure may all differ from your training data. Read the relevant guide in `node_modules/next/dist/docs/` (resolved from this file's directory; in monorepos the `next` package may not be visible from the repo root) before writing any code. Heed deprecation notices.

This block is written and re-added by `next dev` — verify at `node_modules/next/dist/server/lib/generate-agent-files.js`. Removing it from a diff only re-creates the uncommitted change; committing it with your work keeps the tree clean.

<!-- END:nextjs-agent-rules -->
