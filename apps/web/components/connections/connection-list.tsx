"use client"

import { WaypointsIcon } from "lucide-react"
import Link from "next/link"
import { useSearchParams } from "next/navigation"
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

import { CONNECTION_COLUMNS, type ConnectionRow } from "@/components/connections/connection-columns"
import { DataTable } from "@/components/data-table"
import { TEXT_LINK } from "@/components/guide-link"
import { LinkButton } from "@/components/link-button"
import { Problem } from "@/components/problem"
import { $api } from "@/lib/api/query"
import { shortId } from "@/lib/format"
import {
  connectionsPath,
  destinationPath,
  type Ends,
  newConnectionPath,
  sourcePath,
} from "@/lib/navigation"

const rowId = (row: ConnectionRow) => row.connection.id

/** The ends that the address narrows the list to, as it has them. */
function useEnds(): Ends {
  const params = useSearchParams()
  const source = params.get("source")
  const destination = params.get("destination")
  return {
    ...(source === null ? {} : { source }),
    ...(destination === null ? {} : { destination }),
  }
}

/**
 * The link to the page that creates a connection. It starts with the ends that the list is
 * narrowed to.
 */
export function NewConnectionLink({ ends = {} }: { ends?: Ends }) {
  return (
    <LinkButton href={newConnectionPath(ends)} variant="default">
      New connection
    </LinkButton>
  )
}

/** The link to a new connection, with the ends that the address of the list names. */
export function NewConnectionHere() {
  return <NewConnectionLink ends={useEnds()} />
}

/** Gray bars in the place of the list, until the API has answered. */
export function ConnectionListSkeleton() {
  return (
    <div role="status" aria-label="Loading connections" className="grid gap-3 pt-2">
      <Skeleton className="h-6 w-full" />
      <Skeleton className="h-6 w-11/12" />
      <Skeleton className="h-6 w-4/5" />
    </div>
  )
}

/** The names of the sources and the destinations, by their ids, once the API has said them. */
function useNames() {
  const sources = $api.useQuery("get", "/api/sources")
  const destinations = $api.useQuery("get", "/api/destinations")
  const sourceItems = sources.data?.items
  const destinationItems = destinations.data?.items
  return useMemo(
    () => ({
      sources: new Map(sourceItems?.map((source) => [source.id, source.name])),
      destinations: new Map(destinationItems?.map((it) => [it.id, it.name])),
    }),
    [sourceItems, destinationItems]
  )
}

/** What the list is narrowed to, in words, with links to the ends. */
function Narrowed({ ends, names }: { ends: Ends; names: ReturnType<typeof useNames> }) {
  const { source, destination } = ends
  const sourceLink =
    source === undefined ? null : (
      <Link href={sourcePath(source)} className={TEXT_LINK}>
        {names.sources.get(source) ?? shortId(source)}
      </Link>
    )
  const destinationLink =
    destination === undefined ? null : (
      <Link href={destinationPath(destination)} className={TEXT_LINK}>
        {names.destinations.get(destination) ?? shortId(destination)}
      </Link>
    )
  return (
    <div className="flex flex-wrap items-center gap-x-4 gap-y-2 text-sm">
      <p>
        {sourceLink && destinationLink ? (
          <>
            The connections from {sourceLink} to {destinationLink}.
          </>
        ) : sourceLink ? (
          <>The connections of the source {sourceLink}.</>
        ) : (
          <>The connections to the destination {destinationLink}.</>
        )}
      </p>
      <LinkButton href={connectionsPath()}>Show all connections</LinkButton>
    </div>
  )
}

/**
 * The connections of the instance, the oldest first. The address can narrow the list to those
 * of a source or of a destination (`?source=`, `?destination=`), as the API does.
 */
export function ConnectionList() {
  const ends = useEnds()
  const narrowed = ends.source !== undefined || ends.destination !== undefined
  const connections = $api.useQuery("get", "/api/connections", { params: { query: ends } })
  const names = useNames()
  const items = connections.data?.items
  const rows = useMemo(
    () =>
      (items ?? []).map((connection): ConnectionRow => ({
        connection,
        names: {
          source: names.sources.get(connection.sourceId),
          destination: names.destinations.get(connection.destinationId),
        },
      })),
    [items, names]
  )

  const list =
    items === undefined ? (
      connections.isError ? (
        <Problem error={connections.error} onRetry={() => void connections.refetch()} />
      ) : (
        <ConnectionListSkeleton />
      )
    ) : items.length === 0 ? (
      <Empty className="border">
        <EmptyHeader>
          <EmptyMedia variant="icon">
            <WaypointsIcon aria-hidden="true" />
          </EmptyMedia>
          <EmptyTitle>{narrowed ? "No connections here" : "No connections yet"}</EmptyTitle>
          <EmptyDescription>
            A connection sends the events of a source to a destination, all of them or those that
            its filter rules let through. Without one, Postfly stores the events and sends them
            nowhere.
          </EmptyDescription>
        </EmptyHeader>
        <EmptyContent>
          <NewConnectionLink ends={ends} />
        </EmptyContent>
      </Empty>
    ) : (
      <DataTable label="Connections" columns={CONNECTION_COLUMNS} rows={rows} rowId={rowId} />
    )

  return narrowed ? (
    <div className="grid gap-4">
      <Narrowed ends={ends} names={names} />
      {list}
    </div>
  ) : (
    list
  )
}
