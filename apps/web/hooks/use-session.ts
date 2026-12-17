"use client"

import { $api } from "@/lib/api/query"

/**
 * Who is signed in, as the API says it. The answer is asked for again whenever the window gets
 * the focus back, so a sign-out in another tab is noticed here too.
 */
export function useSession() {
  return $api.useQuery("get", "/api/auth/session")
}
