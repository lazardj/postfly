"use client"

import { DownloadIcon } from "lucide-react"
import { useMemo, useState } from "react"

import { Button, buttonVariants } from "@workspace/ui/components/button"
import { Skeleton } from "@workspace/ui/components/skeleton"
import { Tabs, TabsList, TabsTrigger } from "@workspace/ui/components/tabs"
import { cn } from "@workspace/ui/lib/utils"

import { CopyButton } from "@/components/copy-button"
import { apiProblem, messageOf } from "@/lib/api/errors"
import { $api } from "@/lib/api/query"
import type { components } from "@/lib/api/schema"
import { bodyUrl, bodyView, SHOWN_BODY_LIMIT } from "@/lib/events/body"

type Event = components["schemas"]["EventDetailView"]

/** The two ways to look at a body that is JSON. */
type Look = "pretty" | "raw"

/** A link that saves the body as a file: the API answers its address as a file to save. */
function Download({ eventId }: { eventId: string }) {
  return (
    <a
      href={bodyUrl(eventId)}
      download
      // Through `cn`, which takes away what the look of the button says twice.
      className={cn(buttonVariants({ variant: "outline", size: "sm" }))}
    >
      <DownloadIcon aria-hidden="true" />
      Download
    </a>
  )
}

/** The text of a body, in a box of its own that scrolls. */
function BodyText({ label, text, wrapped }: { label: string; text: string; wrapped: boolean }) {
  return (
    <pre
      // With the keyboard too: a box that scrolls has to take the focus for that.
      tabIndex={0}
      aria-label={label}
      className={cn(
        "max-h-[32rem] overflow-auto rounded-lg border bg-muted/40 p-3 font-mono text-xs outline-none focus-visible:ring-3 focus-visible:ring-ring/50",
        wrapped && "wrap-anywhere whitespace-pre-wrap"
      )}
    >
      {text}
    </pre>
  )
}

/**
 * The body of an event. It is shown as text and as nothing else, whatever its sender called
 * it: a body is whatever anyone sent to a source.
 *
 * A body that is JSON is laid out for reading, and there as it was sent too. A body that is no
 * text, or that is larger than the page loads, is there to save as a file.
 */
export function EventBody({ event }: { event: Event }) {
  const [look, setLook] = useState<Look>("pretty")
  const shown = event.bodySize > 0 && event.bodySize <= SHOWN_BODY_LIMIT
  const body = $api.useQuery(
    "get",
    "/api/events/{id}/body",
    { params: { path: { id: event.id } }, parseAs: "arrayBuffer" },
    // The body of an event never changes, so it is asked for once.
    { enabled: shown, staleTime: Infinity, refetchOnWindowFocus: false }
  )
  const bytes = body.data
  const view = useMemo(() => (bytes instanceof ArrayBuffer ? bodyView(bytes) : null), [bytes])
  const text = view?.kind === "text" ? view.text : null
  const pretty = view?.kind === "text" ? view.pretty : null
  const onScreen = pretty !== null && look === "pretty" ? pretty : text

  return (
    <div className="grid gap-3">
      <div className="flex flex-wrap items-center gap-2">
        {pretty !== null ? (
          <Tabs value={look} onValueChange={(value) => setLook(value as Look)}>
            <TabsList aria-label="How the body is shown">
              <TabsTrigger value="pretty">Pretty</TabsTrigger>
              <TabsTrigger value="raw">Raw</TabsTrigger>
            </TabsList>
          </Tabs>
        ) : null}
        <div className="ml-auto flex items-center gap-2">
          {onScreen !== null ? <CopyButton text={onScreen} what="the body" /> : null}
          {event.bodySize > 0 ? <Download eventId={event.id} /> : null}
        </div>
      </div>
      {event.bodySize === 0 ? (
        <p className="text-sm text-muted-foreground">This event has no body.</p>
      ) : !shown ? (
        <p className="text-sm text-muted-foreground">
          The body is too large to show here. Download it to look at it.
        </p>
      ) : view === null ? (
        body.isError ? (
          <div role="alert" className="flex flex-col items-start gap-3 text-sm">
            <p>{messageOf(body.error)}</p>
            {apiProblem(body.error) ? null : (
              <Button variant="outline" size="sm" onClick={() => void body.refetch()}>
                Try again
              </Button>
            )}
          </div>
        ) : (
          <div role="status" aria-label="Loading the body" className="grid gap-2">
            <Skeleton className="h-4 w-2/3" />
            <Skeleton className="h-4 w-1/2" />
            <Skeleton className="h-4 w-3/5" />
          </div>
        )
      ) : onScreen === null ? (
        <p className="text-sm text-muted-foreground">
          The body is not text, so it is not shown here. Download it to look at it.
        </p>
      ) : pretty !== null && look === "pretty" ? (
        <BodyText label="The body, laid out for reading" text={pretty} wrapped={false} />
      ) : (
        <BodyText label="The body as it was sent" text={onScreen} wrapped />
      )}
    </div>
  )
}
