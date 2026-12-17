"use client"

import { type ColumnDef, type RowData, tableFeatures, useTable } from "@tanstack/react-table"

import {
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from "@workspace/ui/components/table"
import { cn } from "@workspace/ui/lib/utils"

/** What a column says about itself besides its cells. */
interface ColumnLook {
  /** Classes for its cells and its heading, such as the ones that hide it on a phone. */
  className?: string
}

/**
 * The parts of TanStack Table that the lists of the app use: none but the table itself. The
 * API sorts, narrows and pages every list, so the table only says which columns there are.
 */
export const tableParts = tableFeatures({ columnMeta: {} as ColumnLook })

// The kind of value of a column is its own. A list of columns has them of every kind.
// eslint-disable-next-line @typescript-eslint/no-explicit-any
export type DataColumn<Row extends RowData> = ColumnDef<typeof tableParts, Row, any>

/**
 * A list as a table: a heading for each column, a row for each thing.
 *
 * The columns and the rows are the same ones from one look to the next (a constant, a memo),
 * or the table works out every row again each time.
 *
 * @param label what the table is called, for whoever does not see it
 * @param stale whether the rows are still those of the question before
 */
export function DataTable<Row extends RowData>({
  label,
  columns,
  rows,
  rowId,
  stale = false,
}: {
  label: string
  columns: DataColumn<Row>[]
  rows: Row[]
  rowId: (row: Row) => string
  stale?: boolean
}) {
  const table = useTable({ features: tableParts, columns, data: rows, getRowId: rowId })
  return (
    <Table
      aria-label={label}
      aria-busy={stale ? true : undefined}
      className={cn("transition-opacity", stale && "opacity-60")}
    >
      <TableHeader>
        {table.getHeaderGroups().map((group) => (
          <TableRow key={group.id}>
            {group.headers.map((header) => (
              <TableHead key={header.id} className={header.column.columnDef.meta?.className}>
                {header.isPlaceholder ? null : <table.FlexRender header={header} />}
              </TableHead>
            ))}
          </TableRow>
        ))}
      </TableHeader>
      <TableBody>
        {table.getRowModel().rows.map((row) => (
          <TableRow key={row.id}>
            {row.getAllCells().map((cell) => (
              <TableCell key={cell.id} className={cell.column.columnDef.meta?.className}>
                <table.FlexRender cell={cell} />
              </TableCell>
            ))}
          </TableRow>
        ))}
      </TableBody>
    </Table>
  )
}
