"use client"

import { Skeleton } from "@workspace/ui/components/skeleton"

import { GuideLink } from "@/components/guide-link"
import { Problem } from "@/components/problem"
import { $api } from "@/lib/api/query"
import { formatDays } from "@/lib/format"
import { OLD_EVENTS_GUIDE, PUBLIC_URL_GUIDE } from "@/lib/navigation"

/** One fact about the instance: what it is called, and what it is. */
function Fact({ name, children }: { name: string; children: React.ReactNode }) {
  return (
    <div className="grid min-w-0 gap-1">
      <dt className="text-muted-foreground">{name}</dt>
      <dd className="min-w-0">{children}</dd>
    </div>
  )
}

/**
 * What the instance is: the version of Postfly, the address that it is reached at, and how long
 * it keeps an event.
 */
export function InstanceFacts() {
  const instance = $api.useQuery("get", "/api/instance")
  const facts = instance.data

  if (facts === undefined) {
    return instance.isError ? (
      <Problem error={instance.error} onRetry={() => void instance.refetch()} />
    ) : (
      <div role="status" aria-label="Loading the instance" className="grid gap-3">
        <Skeleton className="h-6 w-1/3" />
        <Skeleton className="h-6 w-1/2" />
        <Skeleton className="h-6 w-1/3" />
      </div>
    )
  }
  return (
    <dl className="grid gap-x-6 gap-y-3 rounded-lg border p-4 text-sm sm:grid-cols-2">
      <Fact name="Version">
        <span className="tabular-nums">{facts.version}</span>
      </Fact>
      <Fact name="Public URL">
        {/* Cut off at a width that fits a phone: a line that does not wrap counts with all of
            its length. */}
        <code
          className="block max-w-60 truncate font-mono text-xs sm:max-w-md"
          title={facts.publicUrl}
        >
          {facts.publicUrl}
        </code>
        <p className="mt-1 text-xs text-muted-foreground">
          The start of the URL of every source. See{" "}
          <GuideLink href={PUBLIC_URL_GUIDE}>how to set it</GuideLink>.
        </p>
      </Fact>
      <Fact name="Old events">
        <span className="tabular-nums">Deleted after {formatDays(facts.retentionDays)}</span>
        <p className="mt-1 text-xs text-muted-foreground">
          With their deliveries, once a day. See{" "}
          <GuideLink href={OLD_EVENTS_GUIDE}>how to change it</GuideLink>.
        </p>
      </Fact>
    </dl>
  )
}
