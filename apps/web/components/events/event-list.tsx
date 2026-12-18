"use client"

import { keepPreviousData } from "@tanstack/react-query"
import { ChevronLeftIcon, ChevronRightIcon, InboxIcon, SearchXIcon } from "lucide-react"
import Link from "next/link"
import { useMemo, useState } from "react"

import { Button, buttonVariants } from "@workspace/ui/components/button"
import {
  Empty,
  EmptyContent,
  EmptyDescription,
  EmptyHeader,
  EmptyMedia,
  EmptyTitle,
} from "@workspace/ui/components/empty"
import { Skeleton } from "@workspace/ui/components/skeleton"
import { cn } from "@workspace/ui/lib/utils"

import { DataTable } from "@/components/data-table"
import { EVENT_COLUMNS, type EventRow } from "@/components/events/event-columns"
import { EventToolbar } from "@/components/events/event-toolbar"
import { useEventFilters } from "@/hooks/use-event-filters"
import { useMinute } from "@/hooks/use-minute"
import { apiProblem, messageOf } from "@/lib/api/errors"
import { $api, REFRESH_INTERVAL } from "@/lib/api/query"
import { isNarrowed, NO_FILTERS, queryOf, searchOf } from "@/lib/events/filters"

const BARS = ["w-full", "w-11/12", "w-full", "w-10/12", "w-full", "w-11/12", "w-9/12", "w-full"]

/** Gray bars in the place of the list, until the API has answered. */
export function EventListSkeleton() {
  return (
    <div role="status" aria-label="Loading events" className="grid gap-3 pt-2">
      {BARS.map((width, index) => (
        <Skeleton key={index} className={`h-6 ${width}`} />
      ))}
    </div>
  )
}

const rowId = (row: EventRow) => row.event.id

/**
 * The list of events: what Postfly received, the newest first, a page at a time.
 *
 * The list asks the API again every 5 seconds, until it is paused. Only its first page changes
 * by that: a later page starts at a place in the list (the cursor of the API), and what
 * arrives meanwhile is before that place.
 */
export function EventList() {
  const [filters, narrow] = useEventFilters()
  const [paused, setPaused] = useState(false)
  const minute = useMinute()
  const search = searchOf(filters)

  // The places where the pages began that were gone through, the last one being that of the
  // page on the screen. They belong to the filters that they were found with: other filters
  // start at the newest events again.
  const [trail, setTrail] = useState<{ search: string; cursors: string[] }>({
    search,
    cursors: [],
  })
  const cursors = trail.search === search ? trail.cursors : []
  const cursor = cursors.at(-1) ?? null

  const sources = $api.useQuery("get", "/api/sources")
  const events = $api.useQuery(
    "get",
    "/api/events",
    { params: { query: queryOf(filters, minute, cursor) } },
    {
      // A pause is a pause: the list does not move when the window gets the focus back either.
      // And what the API refused, such as a state that is none, it would refuse again.
      refetchInterval: (query) =>
        paused || apiProblem(query.state.error) ? false : REFRESH_INTERVAL,
      refetchOnWindowFocus: (query) => !paused && !apiProblem(query.state.error),
      // The rows of the question before stay until those of the next one are there.
      placeholderData: keepPreviousData,
    }
  )

  const page = events.data
  const names = sources.data?.items
  const rows = useMemo<EventRow[]>(() => {
    const nameOf = names && new Map(names.map((source) => [source.id, source.name]))
    return (page?.items ?? []).map((event) => ({
      event,
      sourceName: nameOf ? (nameOf.get(event.sourceId) ?? null) : undefined,
      now: minute,
    }))
  }, [page, names, minute])

  const clear = () => narrow(NO_FILTERS)
  const note = paused
    ? "Paused"
    : events.isError && page
      ? `Not up to date. ${messageOf(events.error)}`
      : "Updates every 5 seconds"

  return (
    <div className="grid gap-4">
      <EventToolbar
        filters={filters}
        narrow={narrow}
        sources={names}
        paused={paused}
        onPause={(pause) => {
          setPaused(pause)
          if (!pause) {
            // At once, and not only when the next 5 seconds are over.
            void events.refetch()
          }
        }}
        note={note}
      />
      {page === undefined ? (
        events.isError ? (
          <div role="alert" className="flex flex-col items-start gap-3 text-sm">
            <p>{messageOf(events.error)}</p>
            <div className="flex gap-2">
              {/* What the API refused it refuses again. What got no answer may get one now. */}
              {apiProblem(events.error) ? null : (
                <Button variant="outline" size="sm" onClick={() => void events.refetch()}>
                  Try again
                </Button>
              )}
              {isNarrowed(filters) ? (
                <Button variant="outline" size="sm" onClick={clear}>
                  Clear filters
                </Button>
              ) : null}
            </div>
          </div>
        ) : (
          <EventListSkeleton />
        )
      ) : rows.length === 0 ? (
        cursor ? (
          <Nothing
            icon={<SearchXIcon />}
            title="No older events"
            description="The events that were here are gone."
          >
            <Button variant="outline" size="sm" onClick={() => setTrail({ search, cursors: [] })}>
              Back to the newest
            </Button>
          </Nothing>
        ) : isNarrowed(filters) ? (
          <Nothing
            icon={<SearchXIcon />}
            title="No events match"
            description="Nothing that Postfly received fits these filters."
          >
            <Button variant="outline" size="sm" onClick={clear}>
              Clear filters
            </Button>
          </Nothing>
        ) : (
          <Nothing
            icon={<InboxIcon />}
            title="No events yet"
            description="A webhook that one of your sources receives shows up here."
          >
            {/* A link that looks like a button, and is no button for anybody. */}
            <Link
              href="/sources"
              className={cn(buttonVariants({ variant: "outline", size: "sm" }))}
            >
              Go to sources
            </Link>
          </Nothing>
        )
      ) : (
        <>
          <DataTable
            label="Events"
            columns={EVENT_COLUMNS}
            rows={rows}
            rowId={rowId}
            stale={events.isPlaceholderData}
          />
          {cursors.length > 0 || page.nextCursor ? (
            <nav aria-label="Pages of the list" className="flex items-center justify-end gap-2">
              <Button
                variant="outline"
                size="sm"
                disabled={cursors.length === 0 || events.isPlaceholderData}
                onClick={() => setTrail({ search, cursors: cursors.slice(0, -1) })}
              >
                <ChevronLeftIcon aria-hidden="true" />
                Newer
              </Button>
              <Button
                variant="outline"
                size="sm"
                disabled={!page.nextCursor || events.isPlaceholderData}
                onClick={() => {
                  if (page.nextCursor) {
                    setTrail({ search, cursors: [...cursors, page.nextCursor] })
                  }
                }}
              >
                Older
                <ChevronRightIcon aria-hidden="true" />
              </Button>
            </nav>
          ) : null}
        </>
      )}
    </div>
  )
}

/** What stands in the place of the list when it has no rows. */
function Nothing({
  icon,
  title,
  description,
  children,
}: {
  icon: React.ReactNode
  title: string
  description: string
  children: React.ReactNode
}) {
  return (
    <Empty className="border">
      <EmptyHeader>
        <EmptyMedia variant="icon">{icon}</EmptyMedia>
        <EmptyTitle>{title}</EmptyTitle>
        <EmptyDescription>{description}</EmptyDescription>
      </EmptyHeader>
      <EmptyContent>{children}</EmptyContent>
    </Empty>
  )
}
