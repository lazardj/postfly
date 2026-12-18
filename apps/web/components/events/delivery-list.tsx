"use client"

import { RotateCwIcon } from "lucide-react"
import { useMemo } from "react"
import { toast } from "sonner"

import { Button } from "@workspace/ui/components/button"

import { DeliveryStateBadge } from "@/components/delivery-state-badge"
import { HeaderTable } from "@/components/events/header-table"
import { useEventRefresh } from "@/hooks/use-event-refresh"
import { messageOf } from "@/lib/api/errors"
import { $api } from "@/lib/api/query"
import type { components } from "@/lib/api/schema"
import {
  canRetry,
  type Delivery,
  type DeliveryStep,
  isUnderWay,
  loneError,
  originNote,
  storyOf,
} from "@/lib/deliveries/story"
import { formatDuration, formatTime } from "@/lib/format"

type Destination = components["schemas"]["DestinationView"]
type Connection = components["schemas"]["ConnectionView"]
type Attempt = components["schemas"]["AttemptView"]

// The red of a failed delivery, for the words about what went wrong.
const WRONG = "text-red-800 dark:text-red-300"

/** A moment, written for the eye and for the browser. */
function Moment({ at, now }: { at: string; now: number }) {
  return (
    <time dateTime={at} title={at} className="whitespace-nowrap tabular-nums">
      {formatTime(at, now)}
    </time>
  )
}

/** Sends a failed delivery again, and says what the API made of that. */
function RetryButton({
  eventId,
  delivery,
  number,
}: {
  eventId: string
  delivery: Delivery
  number: number
}) {
  const refresh = useEventRefresh(eventId)
  const retry = $api.useMutation("post", "/api/deliveries/{id}/retry", {
    onSuccess: () => toast.success(`Delivery #${number} is on the way again.`),
    onError: (error) => toast.error(messageOf(error)),
    // Also after a refusal: the API refuses what was sent again elsewhere, and the page
    // should show that.
    onSettled: refresh,
  })
  return (
    <Button
      variant="outline"
      size="sm"
      // Until the page has the delivery that repeats this one, and the button is gone.
      disabled={retry.isPending || retry.isSuccess}
      onClick={() => retry.mutate({ params: { path: { id: delivery.id } } })}
    >
      <RotateCwIcon aria-hidden="true" />
      Retry
      <span className="sr-only"> delivery #{number}</span>
    </Button>
  )
}

/** One attempt of a delivery: when, what the destination answered, and how long it took. */
function AttemptItem({
  attempt,
  delivery,
  now,
}: {
  attempt: Attempt
  /** The number of its delivery. */
  delivery: number
  now: number
}) {
  // What the answer is called, for whoever does not see where it stands.
  const answer = `the answer to attempt ${attempt.attemptNumber} of delivery ${delivery}`
  const headers = attempt.responseHeaders ?? []
  const answered = attempt.responseSnippet || headers.length > 0
  return (
    <li className="grid gap-1.5 px-3 py-2">
      <div className="flex flex-wrap items-center gap-x-4 gap-y-1">
        <span className="text-muted-foreground">Attempt {attempt.attemptNumber}</span>
        <Moment at={attempt.attemptedAt} now={now} />
        <span>
          {attempt.statusCode === null ? (
            "No answer"
          ) : (
            <>
              <span className="text-muted-foreground">Status </span>
              <span className="font-mono">{attempt.statusCode}</span>
            </>
          )}
        </span>
        {attempt.durationMs === null ? null : (
          <span className="text-muted-foreground tabular-nums">
            <span className="sr-only">Took </span>
            {formatDuration(attempt.durationMs)}
          </span>
        )}
      </div>
      {attempt.error ? <p className={WRONG}>{attempt.error}</p> : null}
      {answered ? (
        <details className="group">
          <summary className="w-fit cursor-pointer rounded-sm text-muted-foreground outline-none select-none hover:text-foreground focus-visible:ring-3 focus-visible:ring-ring/50">
            The answer
          </summary>
          <div className="grid gap-3 pt-2">
            {attempt.responseSnippet ? (
              <div className="grid gap-1">
                <p className="text-xs text-muted-foreground">
                  Its body. Postfly keeps the first 2 KB.
                </p>
                <pre
                  tabIndex={0}
                  aria-label={`Body of ${answer}`}
                  className="max-h-60 overflow-auto rounded-md border bg-muted/40 p-2 font-mono text-xs wrap-anywhere whitespace-pre-wrap"
                >
                  {attempt.responseSnippet}
                </pre>
              </div>
            ) : null}
            {headers.length > 0 ? (
              <HeaderTable label={`Headers of ${answer}`} headers={headers} />
            ) : null}
          </div>
        </details>
      ) : null}
    </li>
  )
}

/** What is going to happen to a delivery by itself, or why nothing is. */
function Outlook({ delivery, paused, now }: { delivery: Delivery; paused: boolean; now: number }) {
  if (delivery.state === "FILTERED") {
    return <p>Not sent: the filter rules of the connection keep this event out.</p>
  }
  if (!isUnderWay(delivery)) {
    return null
  }
  if (delivery.state === "IN_FLIGHT") {
    return <p>Being sent now.</p>
  }
  if (paused) {
    return <p>The destination is paused. Nothing is sent to it until it is resumed.</p>
  }
  if (delivery.state === "RETRYING" && delivery.nextAttemptAt) {
    return (
      <p>
        Next attempt: <Moment at={delivery.nextAttemptAt} now={now} />
      </p>
    )
  }
  return <p>Waiting for its turn.</p>
}

function DeliveryCard({
  eventId,
  step,
  destination,
  connection,
  now,
}: {
  eventId: string
  step: DeliveryStep
  /** `undefined` while the destinations are on their way, `null` if there is none like it. */
  destination: Destination | null | undefined
  connection: Connection | null | undefined
  now: number
}) {
  const { delivery, number, repeatedBy } = step
  const origin = originNote(step)
  const wrong = loneError(delivery)
  return (
    <li id={`delivery-${number}`} aria-label={`Delivery ${number}`} className="rounded-lg border">
      <div className="flex flex-wrap items-center gap-x-3 gap-y-2 p-3">
        <span className="font-mono text-xs text-muted-foreground">#{number}</span>
        <span className="font-medium wrap-anywhere">
          {destination === undefined ? "…" : (destination?.name ?? "Unknown destination")}
        </span>
        <DeliveryStateBadge state={delivery.state} />
        {origin ? <span className="text-xs text-muted-foreground">{origin}</span> : null}
        <span className="ml-auto flex items-center gap-2 text-sm">
          {repeatedBy !== null ? (
            <a
              href={`#delivery-${repeatedBy}`}
              className="text-orange-700 underline-offset-4 hover:underline dark:text-orange-400"
            >
              Sent again as #{repeatedBy}
            </a>
          ) : canRetry(step) ? (
            <RetryButton eventId={eventId} delivery={delivery} number={number} />
          ) : null}
        </span>
      </div>
      <div className="grid gap-1 px-3 pb-3 text-sm text-muted-foreground">
        <p>
          {connection?.name ? <>Through {connection.name}. </> : null}
          Created <Moment at={delivery.createdAt} now={now} />
        </p>
        <Outlook delivery={delivery} paused={destination?.paused ?? false} now={now} />
        {wrong ? <p className={WRONG}>{wrong}</p> : null}
      </div>
      {delivery.attempts.length > 0 ? (
        <ol aria-label={`Attempts of delivery ${number}`} className="divide-y border-t text-sm">
          {delivery.attempts.map((attempt) => (
            <AttemptItem key={attempt.id} attempt={attempt} delivery={number} now={now} />
          ))}
        </ol>
      ) : null}
    </li>
  )
}

/**
 * What became of an event: its deliveries in the order they were stored, each with its
 * attempts. Nothing here is ever changed. What is sent again is a delivery of its own, which
 * names the one that it repeats.
 *
 * @param destinations the destinations, once the API has said which there are
 * @param connections the connections of the source of the event, likewise
 * @param now the current time, to write the times by
 */
export function DeliveryList({
  eventId,
  deliveries,
  destinations,
  connections,
  now,
}: {
  eventId: string
  deliveries: Delivery[]
  destinations: Destination[] | undefined
  connections: Connection[] | undefined
  now: number
}) {
  const story = useMemo(() => storyOf(deliveries), [deliveries])
  if (story.length === 0) {
    return (
      <p className="text-sm text-muted-foreground">
        No deliveries. The source had no enabled connection when the event arrived.
      </p>
    )
  }
  const among = <Thing extends { id: string }>(things: Thing[] | undefined, id: string) =>
    things ? (things.find((thing) => thing.id === id) ?? null) : undefined
  return (
    <ol className="grid gap-3">
      {story.map((step) => (
        <DeliveryCard
          key={step.delivery.id}
          eventId={eventId}
          step={step}
          destination={among(destinations, step.delivery.destinationId)}
          connection={among(connections, step.delivery.connectionId)}
          now={now}
        />
      ))}
    </ol>
  )
}
