"use client"

import { SendIcon } from "lucide-react"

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
import { DESTINATION_COLUMNS } from "@/components/destinations/destination-columns"
import { LinkButton } from "@/components/link-button"
import { Problem } from "@/components/problem"
import type { components } from "@/lib/api/schema"
import { $api } from "@/lib/api/query"
import { NEW_DESTINATION_PATH } from "@/lib/navigation"

const rowId = (destination: components["schemas"]["DestinationView"]) => destination.id

/** The link to the page that creates a destination. */
export function NewDestinationLink() {
  return (
    <LinkButton href={NEW_DESTINATION_PATH} variant="default">
      New destination
    </LinkButton>
  )
}

/** The destinations of the instance, the oldest first. */
export function DestinationList() {
  const destinations = $api.useQuery("get", "/api/destinations")
  const items = destinations.data?.items

  if (items === undefined) {
    return destinations.isError ? (
      <Problem error={destinations.error} onRetry={() => void destinations.refetch()} />
    ) : (
      <div role="status" aria-label="Loading destinations" className="grid gap-3 pt-2">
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
            <SendIcon aria-hidden="true" />
          </EmptyMedia>
          <EmptyTitle>No destinations yet</EmptyTitle>
          <EmptyDescription>
            A destination is a service that Postfly sends events to. Create one, and connect a
            source to it.
          </EmptyDescription>
        </EmptyHeader>
        <EmptyContent>
          <NewDestinationLink />
        </EmptyContent>
      </Empty>
    )
  }
  return <DataTable label="Destinations" columns={DESTINATION_COLUMNS} rows={items} rowId={rowId} />
}
