"use client"

import { useSearchParams } from "next/navigation"
import { useCallback, useMemo } from "react"

import { type EventFilters, filtersIn, searchOf } from "@/lib/events/filters"

/**
 * The filters of the list of events, which are in the address of the page, and the way to
 * change them.
 *
 * A change rewrites the address in place (`history.replaceState`, which Next.js passes on to
 * `useSearchParams`): the way back leads off the list, not through every filter that was
 * tried. A component that uses this is inside a `Suspense`, as `useSearchParams` asks for in
 * a page that is built ahead.
 */
export function useEventFilters(): [EventFilters, (change: Partial<EventFilters>) => void] {
  const search = useSearchParams().toString()
  const filters = useMemo(() => filtersIn(new URLSearchParams(search)), [search])
  const narrow = useCallback((change: Partial<EventFilters>) => {
    const now = filtersIn(new URLSearchParams(window.location.search))
    // With the path: an address of nothing at all would keep the query string that is there.
    window.history.replaceState(
      null,
      "",
      window.location.pathname + searchOf({ ...now, ...change })
    )
  }, [])
  return [filters, narrow]
}
