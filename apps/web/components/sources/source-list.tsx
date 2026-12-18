"use client"

import { ArrowDownToLineIcon } from "lucide-react"
import { useMemo } from "react"

import {
  Empty,
  EmptyContent,
  EmptyDescription,
  EmptyHeader,
  EmptyMedia,
  EmptyTitle,
} from "@workspace/ui/components/empty"
import { Skeleton } from "@workspace/ui/components/skeleton"

import { DataTable } from "@/components/data-table"
import { LinkButton } from "@/components/link-button"
import { Problem } from "@/components/problem"
import { SOURCE_COLUMNS, type SourceRow } from "@/components/sources/source-columns"
import { $api } from "@/lib/api/query"
import { NEW_SOURCE_PATH } from "@/lib/navigation"

const rowId = (row: SourceRow) => row.source.id

/** The link to the page that creates a source. */
export function NewSourceLink() {
  return (
    <LinkButton href={NEW_SOURCE_PATH} variant="default">
      New source
    </LinkButton>
  )
}

/** The sources of the instance, the oldest first, each with the URL that its webhooks go to. */
export function SourceList() {
  const sources = $api.useQuery("get", "/api/sources")
  const instance = $api.useQuery("get", "/api/instance")
  const items = sources.data?.items
  const publicUrl = instance.data?.publicUrl
  const rows = useMemo(
    () => (items ?? []).map((source): SourceRow => ({ source, publicUrl })),
    [items, publicUrl]
  )

  if (items === undefined) {
    return sources.isError ? (
      <Problem error={sources.error} onRetry={() => void sources.refetch()} />
    ) : (
      <div role="status" aria-label="Loading sources" className="grid gap-3 pt-2">
        <Skeleton className="h-6 w-full" />
        <Skeleton className="h-6 w-11/12" />
        <Skeleton className="h-6 w-4/5" />
      </div>
    )
  }
  if (items.length === 0) {
    return (
      <Empty className="border">
        <EmptyHeader>
          <EmptyMedia variant="icon">
            <ArrowDownToLineIcon aria-hidden="true" />
          </EmptyMedia>
          <EmptyTitle>No sources yet</EmptyTitle>
          <EmptyDescription>
            A source is the address that the webhooks of one sender go to. Create one, and point the
            sender at its URL.
          </EmptyDescription>
        </EmptyHeader>
        <EmptyContent>
          <NewSourceLink />
        </EmptyContent>
      </Empty>
    )
  }
  return <DataTable label="Sources" columns={SOURCE_COLUMNS} rows={rows} rowId={rowId} />
}
