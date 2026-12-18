"use client"

import { createColumnHelper } from "@tanstack/react-table"
import Link from "next/link"

import { type DataColumn, tableParts } from "@/components/data-table"
import { DestinationStatus } from "@/components/destinations/destination-status"
import type { components } from "@/lib/api/schema"
import { destinationPath } from "@/lib/navigation"

type Destination = components["schemas"]["DestinationView"]

const column = createColumnHelper<typeof tableParts, Destination>()

/** The columns of the list of destinations. A constant, as the table asks for. */
export const DESTINATION_COLUMNS: DataColumn<Destination>[] = column.columns([
  column.display({
    id: "name",
    header: "Name",
    cell: ({ row }) => (
      <Link
        href={destinationPath(row.original.id)}
        className="block max-w-64 truncate font-medium text-orange-700 underline-offset-4 hover:underline dark:text-orange-400"
        title={row.original.name}
      >
        {row.original.name}
      </Link>
    ),
  }),
  column.display({
    id: "url",
    header: "URL",
    cell: ({ row }) => (
      <code className="block max-w-96 truncate font-mono text-xs" title={row.original.url}>
        {row.original.url}
      </code>
    ),
  }),
  column.display({
    id: "status",
    header: "Status",
    cell: ({ row }) => <DestinationStatus paused={row.original.paused} />,
  }),
])
