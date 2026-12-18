"use client"

import { createColumnHelper } from "@tanstack/react-table"
import { useMemo } from "react"

import { type DataColumn, DataTable, tableParts } from "@/components/data-table"
import type { components } from "@/lib/api/schema"

type Header = components["schemas"]["HeaderView"]

/** A header with its place among the others: a name can be there twice. */
interface HeaderRow {
  header: Header
  place: number
}

const column = createColumnHelper<typeof tableParts, HeaderRow>()

// A value can be a line of hundreds of characters without a space. It is broken where the
// column ends, so that the table is as wide as the page and no wider.
const COLUMN = "align-top whitespace-normal wrap-anywhere"

/** A name or a value, in the letters of what a program sent. */
const Sent = ({ children }: { children: React.ReactNode }) => (
  <span className="font-mono text-xs">{children}</span>
)

const COLUMNS: DataColumn<HeaderRow>[] = column.columns([
  column.display({
    id: "name",
    header: "Name",
    meta: { className: `w-2/5 sm:w-1/3 ${COLUMN}` },
    cell: ({ row }) => <Sent>{row.original.header.name}</Sent>,
  }),
  column.display({
    id: "value",
    header: "Value",
    meta: { className: COLUMN },
    cell: ({ row }) =>
      row.original.header.redacted ? (
        <span
          className="text-xs text-muted-foreground"
          title="Postfly does not show the value of this header."
        >
          Not shown
        </span>
      ) : (
        <Sent>{row.original.header.value}</Sent>
      ),
  }),
])

const rowId = (row: HeaderRow) => String(row.place)

/**
 * Headers as the API has them, in their order. One that carries a token, a cookie or a
 * signature is there by its name alone.
 *
 * @param label what the table is called, for whoever does not see it
 */
export function HeaderTable({ label, headers }: { label: string; headers: Header[] }) {
  const rows = useMemo(() => headers.map((header, place) => ({ header, place })), [headers])
  return <DataTable label={label} columns={COLUMNS} rows={rows} rowId={rowId} />
}
