"use client"

import { ShieldCheckIcon, ShieldOffIcon } from "lucide-react"
import Link from "next/link"
import { useSearchParams } from "next/navigation"

import { Button, buttonVariants } from "@workspace/ui/components/button"
import { Skeleton } from "@workspace/ui/components/skeleton"
import { cn } from "@workspace/ui/lib/utils"

import { CopyButton } from "@/components/copy-button"
import { DeliveryList } from "@/components/events/delivery-list"
import { EventBody } from "@/components/events/event-body"
import { HeaderTable } from "@/components/events/header-table"
import { ReplayDialog } from "@/components/events/replay-dialog"
import { PageHeader } from "@/components/page-header"
import { useMinute } from "@/hooks/use-minute"
import { apiProblem, messageOf } from "@/lib/api/errors"
import { $api, REFRESH_INTERVAL } from "@/lib/api/query"
import { isUnderWay } from "@/lib/deliveries/story"
import { formatBytes, formatTime } from "@/lib/format"

/** Gray bars in the place of the event, until the API has answered. */
export function EventDetailSkeleton() {
  return (
    <div role="status" aria-label="Loading the event" className="grid gap-4">
      <div className="grid gap-2">
        <Skeleton className="h-6 w-24" />
        <Skeleton className="h-4 w-80 max-w-full" />
      </div>
      <Skeleton className="h-24 w-full" />
      <Skeleton className="h-40 w-full" />
    </div>
  )
}

const BackToEvents = () => (
  <Link href="/events" className={cn(buttonVariants({ variant: "outline", size: "sm" }))}>
    Back to the events
  </Link>
)

/** A part of the page with a heading of its own. */
function Section({ title, children }: { title: string; children: React.ReactNode }) {
  return (
    <section aria-label={title} className="grid gap-3">
      <h2 className="text-sm font-medium">{title}</h2>
      {children}
    </section>
  )
}

/** One line of what the page says about the request: a name and what it is. */
function Fact({ name, children }: { name: string; children: React.ReactNode }) {
  return (
    <div className="grid min-w-0 content-start gap-0.5">
      <dt className="text-xs text-muted-foreground">{name}</dt>
      <dd className="wrap-anywhere">{children}</dd>
    </div>
  )
}

/**
 * The page of one event: the request as it arrived, and what became of it. The address names
 * the event: `/events/view?id=...`.
 */
export function EventDetail() {
  const id = useSearchParams().get("id")
  if (!id) {
    return (
      <div role="alert" className="flex flex-col items-start gap-3 text-sm">
        <p>This address names no event.</p>
        <BackToEvents />
      </div>
    )
  }
  // An event of its own for every id: nothing of the one before stays on the screen.
  return <EventOf key={id} id={id} />
}

function EventOf({ id }: { id: string }) {
  const now = useMinute()
  const found = $api.useQuery(
    "get",
    "/api/events/{id}",
    { params: { path: { id } } },
    {
      // An event changes by itself for as long as one of its deliveries is not at an end.
      // And what the API refused, such as an id that is none, it would refuse again.
      refetchInterval: (query) =>
        !apiProblem(query.state.error) && query.state.data?.deliveries.some(isUnderWay)
          ? REFRESH_INTERVAL
          : false,
      refetchOnWindowFocus: (query) => !apiProblem(query.state.error),
    }
  )
  const event = found.data
  const sources = $api.useQuery("get", "/api/sources")
  // Whether a destination is paused says why a delivery waits, so the destinations are
  // followed for as long as the event is.
  const underWay = event?.deliveries.some(isUnderWay) ?? false
  const destinations = $api.useQuery("get", "/api/destinations", undefined, {
    refetchInterval: underWay ? REFRESH_INTERVAL : false,
  })
  const connections = $api.useQuery(
    "get",
    "/api/connections",
    { params: { query: { source: event?.sourceId } } },
    { enabled: event !== undefined }
  )

  if (event === undefined) {
    return found.isError ? (
      <div role="alert" className="flex flex-col items-start gap-3 text-sm">
        <p>{messageOf(found.error)}</p>
        <div className="flex gap-2">
          {/* What the API refused it refuses again. What got no answer may get one now. */}
          {apiProblem(found.error) ? null : (
            <Button variant="outline" size="sm" onClick={() => void found.refetch()}>
              Try again
            </Button>
          )}
          <BackToEvents />
        </div>
      </div>
    ) : (
      <EventDetailSkeleton />
    )
  }

  const source = sources.data?.items.find((known) => known.id === event.sourceId)
  return (
    <>
      <PageHeader
        title="Event"
        description={
          <span className="inline-flex flex-wrap items-center gap-2">
            <code className="font-mono text-xs wrap-anywhere">{event.id}</code>
            <CopyButton text={event.id} what="the id of the event" />
          </span>
        }
      >
        <ReplayDialog eventId={event.id} sourceId={event.sourceId} />
      </PageHeader>
      {found.isError ? (
        <p role="status" className="text-xs text-muted-foreground">
          Not up to date. {messageOf(found.error)}
        </p>
      ) : null}
      <dl className="grid gap-x-6 gap-y-3 rounded-lg border p-4 text-sm sm:grid-cols-2 lg:grid-cols-3">
        <Fact name="Received">
          <time dateTime={event.receivedAt} title={event.receivedAt} className="tabular-nums">
            {formatTime(event.receivedAt, now)}
          </time>
        </Fact>
        <Fact name="Source">
          {sources.data === undefined ? (
            "…"
          ) : source ? (
            source.name
          ) : (
            <span className="text-muted-foreground" title={event.sourceId}>
              Unknown source
            </span>
          )}
        </Fact>
        <Fact name="Verification">
          {event.verified ? (
            <span className="inline-flex items-center gap-1.5">
              <ShieldCheckIcon
                aria-hidden="true"
                className="size-3.5 text-emerald-700 dark:text-emerald-400"
              />
              Verified: the source checked the signature.
            </span>
          ) : (
            <span className="inline-flex items-center gap-1.5 text-muted-foreground">
              <ShieldOffIcon aria-hidden="true" className="size-3.5" />
              Not verified: the source checks no signature.
            </span>
          )}
        </Fact>
        <Fact name="Request">
          <code className="font-mono text-xs">
            {event.method} {event.path}
            {event.query ? `?${event.query}` : ""}
          </code>
        </Fact>
        <Fact name="Body">
          {event.contentType ?? "No content type"}, {formatBytes(event.bodySize)}
        </Fact>
        <Fact name="Dedupe key">
          {event.dedupeKey ? (
            <code className="font-mono text-xs">{event.dedupeKey}</code>
          ) : (
            <span className="text-muted-foreground">None</span>
          )}
        </Fact>
      </dl>
      <Section title="Deliveries">
        <DeliveryList
          eventId={event.id}
          deliveries={event.deliveries}
          destinations={destinations.data?.items}
          connections={connections.data?.items}
          now={now}
        />
      </Section>
      <Section title="Body">
        <EventBody event={event} />
      </Section>
      <Section title="Headers">
        {event.headers.length === 0 ? (
          <p className="text-sm text-muted-foreground">The request had no headers.</p>
        ) : (
          <HeaderTable label="Headers of the request" headers={event.headers} />
        )}
      </Section>
    </>
  )
}
