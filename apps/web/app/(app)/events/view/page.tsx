import type { Metadata } from "next"
import { Suspense } from "react"

import { EventDetail, EventDetailSkeleton } from "@/components/events/event-detail"

export const metadata: Metadata = { title: "Event" }

export default function EventPage() {
  return (
    // The page reads the id of its event from the address, which a page that is built ahead
    // does not have yet. Until the browser has it, the bars stand in.
    <Suspense fallback={<EventDetailSkeleton />}>
      <EventDetail />
    </Suspense>
  )
}
