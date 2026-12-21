"use client"

import { useRouter } from "next/navigation"
import { useEffect } from "react"

import { HOME_PATH } from "@/lib/auth/guard"

/**
 * The address of Postfly without a path leads to the dashboard. A static export has no redirects
 * of a server, so the page goes there itself.
 */
export default function Page() {
  const router = useRouter()

  useEffect(() => {
    router.replace(HOME_PATH)
  }, [router])

  return null
}
