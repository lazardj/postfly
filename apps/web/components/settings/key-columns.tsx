"use client"

import { createColumnHelper } from "@tanstack/react-table"
import { CircleCheckIcon, CircleSlashIcon } from "lucide-react"

import { Badge } from "@workspace/ui/components/badge"
import { Button } from "@workspace/ui/components/button"

import { type DataColumn, tableParts } from "@/components/data-table"
import { formatTime } from "@/lib/format"
import { type ApiKey, isRevoked, startOf } from "@/lib/settings/keys"

/** A row of the list: one key. */
export interface KeyRow {
  key: ApiKey
  /** The current time, to the minute, to know the current year by. */
  now: number
  /** Asks whether to revoke the key. */
  ask: (key: ApiKey) => void
}

const column = createColumnHelper<typeof tableParts, KeyRow>()

function Moment({ at, now }: { at: string; now: number }) {
  return (
    <time dateTime={at} title={at}>
      {formatTime(at, now)}
    </time>
  )
}

/** Whether a key lets a program in, as a badge: an icon, a word and a color. */
function KeyStatus({ revoked }: { revoked: boolean }) {
  return revoked ? (
    <Badge
      variant="outline"
      className="border-stone-200 bg-stone-100 text-stone-700 dark:border-stone-700 dark:bg-stone-800 dark:text-stone-300"
    >
      <CircleSlashIcon aria-hidden="true" />
      Revoked
    </Badge>
  ) : (
    <Badge
      variant="outline"
      className="border-emerald-200 bg-emerald-50 text-emerald-800 dark:border-emerald-900 dark:bg-emerald-950 dark:text-emerald-300"
    >
      <CircleCheckIcon aria-hidden="true" />
      Active
    </Badge>
  )
}

/** The columns of the list of API keys. A constant, as the table asks for. */
export const KEY_COLUMNS: DataColumn<KeyRow>[] = column.columns([
  column.display({
    id: "name",
    header: "Name",
    cell: ({ row }) => (
      <span
        className="block max-w-36 truncate font-medium sm:max-w-64"
        title={row.original.key.name}
      >
        {row.original.key.name}
      </span>
    ),
  }),
  column.display({
    id: "key",
    header: "Key",
    meta: { className: "hidden sm:table-cell" },
    cell: ({ row }) => <code className="font-mono text-xs">{startOf(row.original.key)}</code>,
  }),
  column.display({
    id: "status",
    header: "Status",
    cell: ({ row }) => {
      const { key, now } = row.original
      return (
        <span className="flex flex-wrap items-center gap-x-2 gap-y-1">
          <KeyStatus revoked={isRevoked(key)} />
          {key.revokedAt === null ? null : (
            <span className="hidden text-xs text-muted-foreground tabular-nums md:inline">
              <Moment at={key.revokedAt} now={now} />
            </span>
          )}
        </span>
      )
    },
  }),
  column.display({
    id: "created",
    header: "Created",
    meta: { className: "hidden whitespace-nowrap tabular-nums md:table-cell" },
    cell: ({ row }) => <Moment at={row.original.key.createdAt} now={row.original.now} />,
  }),
  column.display({
    id: "used",
    header: "Last used",
    meta: { className: "hidden whitespace-nowrap tabular-nums lg:table-cell" },
    cell: ({ row }) => {
      const { key, now } = row.original
      return key.lastUsedAt === null ? (
        <span className="text-muted-foreground">Never</span>
      ) : (
        <Moment at={key.lastUsedAt} now={now} />
      )
    },
  }),
  column.display({
    id: "revoke",
    header: () => <span className="sr-only">Revoke</span>,
    meta: { className: "text-right" },
    cell: ({ row }) => {
      const { key, ask } = row.original
      return isRevoked(key) ? null : (
        <Button variant="outline" size="sm" onClick={() => ask(key)}>
          Revoke
          <span className="sr-only"> {key.name}</span>
        </Button>
      )
    },
  }),
])
