"use client"

import { createColumnHelper } from "@tanstack/react-table"
import { RotateCwIcon } from "lucide-react"
import Link from "next/link"

import { Button } from "@workspace/ui/components/button"

import { type DataColumn, tableParts } from "@/components/data-table"
import { useDestination } from "@/components/deliveries/use-destination"
import { DestinationStatus } from "@/components/destinations/destination-status"
import { TEXT_LINK } from "@/components/guide-link"
import type { components } from "@/lib/api/schema"
import { calledBy } from "@/lib/deliveries/failed"
import { formatTime } from "@/lib/format"
import { destinationPath } from "@/lib/navigation"

export type AtDestination = components["schemas"]["AtDestination"]

/** A row of the list: the deliveries that failed at one destination. */
export interface FailedRow {
  failed: AtDestination
  /** The current time, to the minute, to know the current year by. */
  now: number
  /** Asks whether to retry them. */
  ask: (failed: AtDestination) => void
}

const column = createColumnHelper<typeof tableParts, FailedRow>()

function DestinationName({ id }: { id: string }) {
  const destination = useDestination(id)
  if (destination === undefined) {
    // Not "unknown": the name is on its way.
    return <span className="text-muted-foreground">…</span>
  }
  return destination === null ? (
    <span className="text-muted-foreground" title={id}>
      Unknown destination
    </span>
  ) : (
    <Link
      href={destinationPath(id)}
      // Narrow enough on a phone for the button of the row to stay in view.
      className={`block max-w-36 truncate font-medium sm:max-w-64 ${TEXT_LINK}`}
      title={destination.name}
    >
      {destination.name}
    </Link>
  )
}

function Status({ id }: { id: string }) {
  const destination = useDestination(id)
  return destination ? <DestinationStatus paused={destination.paused} /> : null
}

function Moment({ at, now }: { at: string; now: number }) {
  return (
    <time dateTime={at} title={at}>
      {formatTime(at, now)}
    </time>
  )
}

function RetryButton({ row }: { row: FailedRow }) {
  const id = row.failed.destinationId
  const destination = useDestination(id)
  return (
    <Button variant="outline" size="sm" onClick={() => row.ask(row.failed)}>
      <RotateCwIcon aria-hidden="true" />
      Retry
      <span className="sr-only"> the failed deliveries to {calledBy(destination, id)}</span>
    </Button>
  )
}

/** The columns of the list of failed deliveries. A constant, as the table asks for. */
export const FAILED_COLUMNS: DataColumn<FailedRow>[] = column.columns([
  column.display({
    id: "destination",
    header: "Destination",
    cell: ({ row }) => <DestinationName id={row.original.failed.destinationId} />,
  }),
  column.display({
    id: "status",
    header: "Status",
    meta: { className: "hidden sm:table-cell" },
    cell: ({ row }) => <Status id={row.original.failed.destinationId} />,
  }),
  column.display({
    id: "count",
    header: "Failed",
    meta: { className: "text-right tabular-nums" },
    cell: ({ row }) => row.original.failed.count,
  }),
  column.display({
    id: "last",
    header: "Last failed",
    meta: { className: "hidden whitespace-nowrap tabular-nums sm:table-cell" },
    cell: ({ row }) => <Moment at={row.original.failed.lastFailedAt} now={row.original.now} />,
  }),
  column.display({
    id: "first",
    header: "First failed",
    meta: { className: "hidden whitespace-nowrap tabular-nums md:table-cell" },
    cell: ({ row }) => <Moment at={row.original.failed.firstFailedAt} now={row.original.now} />,
  }),
  column.display({
    id: "retry",
    header: () => <span className="sr-only">Retry</span>,
    meta: { className: "text-right" },
    cell: ({ row }) => <RetryButton row={row.original} />,
  }),
])
