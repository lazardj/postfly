"use client"

import Link from "next/link"

import { Skeleton } from "@workspace/ui/components/skeleton"

import { DeliveryStateBadge } from "@/components/delivery-state-badge"
import { Problem } from "@/components/problem"
import { $api } from "@/lib/api/query"
import { nowNumbers } from "@/lib/dashboard/now"

/** The places of the numbers while they are on their way. */
const PLACES = ["in-flight", "pending", "retrying", "failed"]

/**
 * How many deliveries are in each state that asks for a look, as `/api/stats` counts them: a
 * link for each, to where they are. The state is said by its badge, in words and with an icon,
 * and the number is in the color of the text.
 */
export function NowNumbers() {
  // The sidebar asks for the stats every 5 seconds, for the number at its item, and the page
  // shows what it gets. Asking here as well would ask twice.
  const stats = $api.useQuery("get", "/api/stats")

  if (!stats.data) {
    return stats.isError ? (
      <Problem error={stats.error} onRetry={() => void stats.refetch()} />
    ) : (
      <div
        role="status"
        aria-label="Loading the deliveries"
        className="grid grid-cols-2 gap-3 lg:grid-cols-4"
      >
        {PLACES.map((place) => (
          <Skeleton key={place} className="h-28 rounded-xl" />
        ))}
      </div>
    )
  }
  return (
    <ul className="grid grid-cols-2 gap-3 lg:grid-cols-4">
      {nowNumbers(stats.data).map((number) => (
        <li key={number.state}>
          <Link
            href={number.href}
            className="flex h-full flex-col items-start gap-2 rounded-xl border bg-card p-4 text-card-foreground transition-colors outline-none hover:bg-accent focus-visible:border-ring focus-visible:ring-3 focus-visible:ring-ring/50"
          >
            <DeliveryStateBadge state={number.state} />
            <span className="text-3xl font-semibold tracking-tight tabular-nums">
              {number.count.toLocaleString("en-US")}
            </span>
            <span className="text-xs text-muted-foreground">{number.caption}</span>
          </Link>
        </li>
      ))}
    </ul>
  )
}
