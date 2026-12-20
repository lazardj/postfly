"use client"

import { useSearchParams } from "next/navigation"
import { useCallback } from "react"

import { type Period, periodIn, searchOfPeriod } from "@/lib/dashboard/activity"

/**
 * The period that the dashboard counts the activity of, which is in the address of the page,
 * and the way to choose another one.
 *
 * A choice rewrites the address in place (`history.replaceState`), as the filters of the events
 * do: the way back leads off the dashboard, not through every period that was looked at. A
 * component that uses this is inside a `Suspense`, as `useSearchParams` asks for.
 */
export function usePeriod(): [Period, (period: Period) => void] {
  const period = periodIn(useSearchParams())
  const choose = useCallback((next: Period) => {
    // With the path: an address of nothing at all would keep the query string that is there.
    window.history.replaceState(null, "", window.location.pathname + searchOfPeriod(next))
  }, [])
  return [period, choose]
}
