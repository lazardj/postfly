"use client"

import { createColumnHelper } from "@tanstack/react-table"
import Link from "next/link"

import { type DataColumn, tableParts } from "@/components/data-table"
import { EnabledStatus } from "@/components/enabled-status"
import type { components } from "@/lib/api/schema"
import { connectionTitle, type EndNames, filterSummary } from "@/lib/connections/title"
import { shortId } from "@/lib/format"
import { connectionPath, destinationPath, sourcePath } from "@/lib/navigation"

/** A connection of the list, with the names of its ends, once the API has said them. */
export interface ConnectionRow {
  connection: components["schemas"]["ConnectionView"]
  names: EndNames
}

const column = createColumnHelper<typeof tableParts, ConnectionRow>()

const LINK =
  "block max-w-64 truncate text-orange-700 underline-offset-4 hover:underline dark:text-orange-400"

/** The columns of the list of connections. A constant, as the table asks for. */
export const CONNECTION_COLUMNS: DataColumn<ConnectionRow>[] = column.columns([
  column.display({
    id: "name",
    header: "Name",
    cell: ({ row }) => {
      const title = connectionTitle(row.original.connection, row.original.names)
      return (
        <Link
          href={connectionPath(row.original.connection.id)}
          className={`${LINK} font-medium`}
          title={title}
        >
          {title}
        </Link>
      )
    },
  }),
  column.display({
    id: "source",
    header: "Source",
    cell: ({ row }) => {
      const { connection, names } = row.original
      const name = names.source ?? shortId(connection.sourceId)
      return (
        <Link href={sourcePath(connection.sourceId)} className={LINK} title={name}>
          {name}
        </Link>
      )
    },
  }),
  column.display({
    id: "destination",
    header: "Destination",
    cell: ({ row }) => {
      const { connection, names } = row.original
      const name = names.destination ?? shortId(connection.destinationId)
      return (
        <Link href={destinationPath(connection.destinationId)} className={LINK} title={name}>
          {name}
        </Link>
      )
    },
  }),
  column.display({
    id: "filter",
    header: "Filter",
    cell: ({ row }) => filterSummary(row.original.connection.filterRules.length),
  }),
  column.display({
    id: "status",
    header: "Status",
    cell: ({ row }) => <EnabledStatus enabled={row.original.connection.enabled} />,
  }),
])
