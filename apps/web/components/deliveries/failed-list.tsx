"use client"

import { CircleCheckIcon } from "lucide-react"
import { useCallback, useMemo, useState } from "react"

import {
  Empty,
  EmptyDescription,
  EmptyHeader,
  EmptyMedia,
  EmptyTitle,
} from "@workspace/ui/components/empty"
import { Skeleton } from "@workspace/ui/components/skeleton"

import { DataTable } from "@/components/data-table"
import {
  type AtDestination,
  FAILED_COLUMNS,
  type FailedRow,
} from "@/components/deliveries/failed-columns"
import { RetryFailed } from "@/components/deliveries/retry-failed"
import { Problem } from "@/components/problem"
import { useMinute } from "@/hooks/use-minute"
import { $api } from "@/lib/api/query"

const rowId = (row: FailedRow) => row.failed.destinationId

/** The destination that a retry is asked for, and the how-manieth question that is. */
interface Asked {
  failed: AtDestination
  number: number
}

/**
 * The destinations where deliveries failed that nothing repeats, the one with the most first,
 * as the API counts them.
 */
export function FailedList() {
  const now = useMinute()
  // The sidebar asks for the stats every 5 seconds, for the number at its item, and the list
  // shows what it gets. Asking here as well would ask twice.
  const stats = $api.useQuery("get", "/api/stats")
  const byDestination = stats.data?.failed.byDestination

  const [asked, setAsked] = useState<Asked | null>(null)
  const [open, setOpen] = useState(false)
  const ask = useCallback((failed: AtDestination) => {
    // A question of its own each time, so that nothing of the one before is left.
    setAsked((before) => ({ failed, number: (before?.number ?? 0) + 1 }))
    setOpen(true)
  }, [])
  const rows = useMemo(
    () => byDestination?.map((failed) => ({ failed, now, ask })),
    [byDestination, now, ask]
  )

  // Stays while it closes, with what it asked about.
  const question = asked ? (
    <RetryFailed key={asked.number} failed={asked.failed} open={open} onOpenChange={setOpen} />
  ) : null

  if (rows === undefined) {
    return stats.isError ? (
      <Problem error={stats.error} onRetry={() => void stats.refetch()} />
    ) : (
      <div role="status" aria-label="Loading failed deliveries" className="grid gap-3 pt-2">
        <Skeleton className="h-6 w-full" />
        <Skeleton className="h-6 w-11/12" />
        <Skeleton className="h-6 w-4/5" />
      </div>
    )
  }
  if (rows.length === 0) {
    return (
      <>
        <Empty className="border">
          <EmptyHeader>
            <EmptyMedia variant="icon">
              <CircleCheckIcon aria-hidden="true" />
            </EmptyMedia>
            <EmptyTitle>Nothing failed</EmptyTitle>
            <EmptyDescription>
              A delivery that has used up the attempts of its retry policy is listed here, by its
              destination, until it is sent again.
            </EmptyDescription>
          </EmptyHeader>
        </Empty>
        {question}
      </>
    )
  }
  return (
    <>
      <DataTable
        label="Failed deliveries by destination"
        columns={FAILED_COLUMNS}
        rows={rows}
        rowId={rowId}
      />
      {question}
    </>
  )
}
