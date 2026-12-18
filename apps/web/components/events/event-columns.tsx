"use client"

import { createColumnHelper } from "@tanstack/react-table"
import { ShieldCheckIcon, ShieldOffIcon } from "lucide-react"
import Link from "next/link"

import { type DataColumn, tableParts } from "@/components/data-table"
import { DeliveryStateBadge } from "@/components/delivery-state-badge"
import type { components } from "@/lib/api/schema"
import { deliveryNotes } from "@/lib/deliveries/states"
import { formatBytes, formatTime, shortId } from "@/lib/format"
import { eventPath } from "@/lib/navigation"

/** An event of the list, with what its row shows and the API does not say with it. */
export interface EventRow {
  event: components["schemas"]["EventView"]
  /**
   * The name of its source: `null` if the list of sources does not have it, and nothing while
   * that list is on its way.
   */
  sourceName: string | null | undefined
  /** The current time, to write the time of the event by. */
  now: number
}

const column = createColumnHelper<typeof tableParts, EventRow>()

/**
 * The columns of the list of events. A constant: the table works out its rows again whenever
 * it is given other columns.
 */
export const EVENT_COLUMNS: DataColumn<EventRow>[] = column.columns([
  column.display({
    id: "received",
    header: "Received",
    meta: { className: "whitespace-nowrap tabular-nums" },
    cell: ({ row }) => {
      const { event, now } = row.original
      return (
        <time dateTime={event.receivedAt} title={event.receivedAt}>
          {formatTime(event.receivedAt, now)}
        </time>
      )
    },
  }),
  column.display({
    id: "source",
    header: "Source",
    cell: ({ row }) => {
      const { event, sourceName } = row.original
      if (sourceName === undefined) {
        // Not "unknown": the name is on its way.
        return <span className="text-muted-foreground">…</span>
      }
      return sourceName === null ? (
        <span className="text-muted-foreground" title={event.sourceId}>
          Unknown source
        </span>
      ) : (
        <span className="block max-w-56 truncate" title={sourceName}>
          {sourceName}
        </span>
      )
    },
  }),
  column.display({
    id: "event",
    header: "Event",
    cell: ({ row }) => (
      <Link
        href={eventPath(row.original.event.id)}
        className="text-orange-700 underline-offset-4 hover:underline dark:text-orange-400"
      >
        <code className="font-mono text-xs" title={row.original.event.id}>
          {shortId(row.original.event.id)}
        </code>
      </Link>
    ),
  }),
  column.display({
    id: "verification",
    header: "Verification",
    meta: { className: "whitespace-nowrap" },
    cell: ({ row }) =>
      row.original.event.verified ? (
        <span className="inline-flex items-center gap-1.5">
          <ShieldCheckIcon
            aria-hidden="true"
            className="size-3.5 text-emerald-700 dark:text-emerald-400"
          />
          Verified
        </span>
      ) : (
        <span
          className="inline-flex items-center gap-1.5 text-muted-foreground"
          title="The source checks no signature."
        >
          <ShieldOffIcon aria-hidden="true" className="size-3.5" />
          Not verified
        </span>
      ),
  }),
  column.display({
    id: "deliveries",
    header: "Deliveries",
    cell: ({ row }) => {
      const notes = deliveryNotes(row.original.event.deliveryCounts)
      return notes.length === 0 ? (
        <span className="text-muted-foreground">No deliveries</span>
      ) : (
        <span className="flex flex-wrap gap-1">
          {notes.map((note) => (
            <DeliveryStateBadge key={note.state} state={note.state}>
              {note.text}
            </DeliveryStateBadge>
          ))}
        </span>
      )
    },
  }),
  column.display({
    id: "size",
    header: "Size",
    meta: { className: "hidden text-right whitespace-nowrap tabular-nums lg:table-cell" },
    cell: ({ row }) => formatBytes(row.original.event.bodySize),
  }),
])
