import type { NextConfig } from "next"
import { PHASE_DEVELOPMENT_SERVER } from "next/constants"

// In production Spring Boot serves this app (a static export) and the API from one origin.
// In development the app runs on :3000, so `next dev` proxies API calls to Spring Boot.
const devApiUrl = process.env.POSTFLY_DEV_API_URL ?? "http://localhost:8080"

export default function nextConfig(phase: string): NextConfig {
  const config: NextConfig = {
    output: "export",
    images: { unoptimized: true },
    transpilePackages: ["@workspace/ui"],
  }

  if (phase === PHASE_DEVELOPMENT_SERVER) {
    // A static export has no rewrites, so the proxy exists only in `next dev`. Next.js warns
    // that rewrites "will not automatically work" with `output: "export"`; that is expected.
    config.rewrites = async () => [
      { source: "/api/:path*", destination: `${devApiUrl}/api/:path*` },
    ]
  }

  return config
}
