"use client"

import { useState, useSyncExternalStore } from "react"

import { pageCookies } from "@/lib/cookies"
import { sidebarOpenIn } from "@/lib/sidebar-state"

/** The cookie changes only through the sidebar itself, which says so in `chosen`. */
const neverChanges = () => () => {}
const whenNoPageIsThere = () => true

/**
 * Whether the sidebar is open, and the way to say so.
 *
 * The page as Next.js built it has the sidebar open, because nothing reads a cookie at build
 * time. Once the page runs in the browser, it goes by the cookie in which the sidebar keeps
 * what the visitor chose last. What the visitor chooses on this page counts by itself, so
 * that the sidebar also folds in a browser that keeps no cookies.
 */
export function useSidebarOpen(): [open: boolean, setOpen: (open: boolean) => void] {
  const remembered = useSyncExternalStore(
    neverChanges,
    () => sidebarOpenIn(pageCookies()),
    whenNoPageIsThere
  )
  const [chosen, setChosen] = useState<boolean | null>(null)

  return [chosen ?? remembered, setChosen]
}
