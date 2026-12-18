"use client"

import { KeyRoundIcon } from "lucide-react"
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
import { Problem } from "@/components/problem"
import { KEY_COLUMNS, type KeyRow } from "@/components/settings/key-columns"
import { RevokeKey } from "@/components/settings/revoke-key"
import { useMinute } from "@/hooks/use-minute"
import { $api } from "@/lib/api/query"
import type { ApiKey } from "@/lib/settings/keys"

const rowId = (row: KeyRow) => row.key.id

/** The key that a revocation is asked for, and the how-manieth question that is. */
interface Asked {
  key: ApiKey
  number: number
}

/** The API keys of the instance, the newest first, the revoked ones too. */
export function KeyList() {
  const now = useMinute()
  const keys = $api.useQuery("get", "/api/api-keys")
  const items = keys.data?.items

  const [asked, setAsked] = useState<Asked | null>(null)
  const [open, setOpen] = useState(false)
  const ask = useCallback((key: ApiKey) => {
    // A question of its own each time, so that nothing of the one before is left.
    setAsked((before) => ({ key, number: (before?.number ?? 0) + 1 }))
    setOpen(true)
  }, [])
  const rows = useMemo(() => items?.map((key) => ({ key, now, ask })), [items, now, ask])

  if (rows === undefined) {
    return keys.isError ? (
      <Problem error={keys.error} onRetry={() => void keys.refetch()} />
    ) : (
      <div role="status" aria-label="Loading API keys" className="grid gap-3 pt-2">
        <Skeleton className="h-6 w-full" />
        <Skeleton className="h-6 w-4/5" />
      </div>
    )
  }
  if (rows.length === 0) {
    return (
      <Empty className="border">
        <EmptyHeader>
          <EmptyMedia variant="icon">
            <KeyRoundIcon aria-hidden="true" />
          </EmptyMedia>
          <EmptyTitle>No API keys yet</EmptyTitle>
          <EmptyDescription>
            A program, such as a deploy script, uses the API with a key of its own.
          </EmptyDescription>
        </EmptyHeader>
      </Empty>
    )
  }
  return (
    <>
      <DataTable label="API keys" columns={KEY_COLUMNS} rows={rows} rowId={rowId} />
      {/* Stays while it closes, with the key that it asked about. */}
      {asked ? (
        <RevokeKey key={asked.number} apiKey={asked.key} open={open} onOpenChange={setOpen} />
      ) : null}
    </>
  )
}
