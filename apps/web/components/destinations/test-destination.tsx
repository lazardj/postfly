"use client"

import { Loader2Icon, SendIcon } from "lucide-react"

import { Button } from "@workspace/ui/components/button"

import { DeliveryStateBadge } from "@/components/delivery-state-badge"
import { messageOf } from "@/lib/api/errors"
import { $api } from "@/lib/api/query"
import type { components } from "@/lib/api/schema"
import { formatDuration } from "@/lib/format"

type Destination = components["schemas"]["DestinationView"]
type TestResult = components["schemas"]["TestResult"]

/**
 * What came of a test request: whether the destination took it, as a delivery counts, its
 * status, how long it took, and the start of its answer. The answer is whatever the
 * destination sent back, so it is shown as text and as nothing else.
 */
function Outcome({ result }: { result: TestResult }) {
  return (
    <section
      aria-label="What came of the test request"
      className="grid gap-2 rounded-lg border p-3"
    >
      <div className="flex flex-wrap items-center gap-2 text-sm">
        <DeliveryStateBadge state={result.succeeded ? "SUCCEEDED" : "FAILED"} />
        <span>{result.statusCode === null ? "No answer" : `Status ${result.statusCode}`}</span>
        {result.durationMs === null ? null : (
          <span className="text-muted-foreground">{formatDuration(result.durationMs)}</span>
        )}
      </div>
      {result.error ? <p className="text-sm">{result.error}</p> : null}
      {result.responseSnippet ? (
        <div className="grid gap-1">
          <p className="text-xs text-muted-foreground">The start of the answer</p>
          <pre
            aria-label="The start of the answer"
            className="max-h-64 overflow-auto rounded-md bg-muted/40 px-3 py-2 font-mono text-xs leading-5 wrap-anywhere whitespace-pre-wrap"
          >
            {result.responseSnippet}
          </pre>
        </div>
      ) : null}
    </section>
  )
}

/**
 * The button that sends a test request to a destination, and what came of it. The request is
 * sent as a delivery is, to the destination as it is saved, also while it is paused.
 */
export function TestDestination({ destination }: { destination: Destination }) {
  const test = $api.useMutation("post", "/api/destinations/{id}/test")

  return (
    <div className="grid justify-items-start gap-3">
      <Button
        variant="outline"
        disabled={test.isPending}
        onClick={() => test.mutate({ params: { path: { id: destination.id } } })}
      >
        {test.isPending ? (
          <Loader2Icon aria-hidden="true" className="animate-spin" />
        ) : (
          <SendIcon aria-hidden="true" />
        )}
        Send a test request
      </Button>
      {/* Said when it is there, for whoever does not see it come. */}
      <div aria-live="polite" className="w-full">
        {test.isError ? (
          <p role="alert" className="text-sm text-red-800 dark:text-red-300">
            {messageOf(test.error)}
          </p>
        ) : null}
        {test.data ? <Outcome result={test.data} /> : null}
      </div>
    </div>
  )
}
