import type { Metadata } from "next"
import { Suspense } from "react"

import { EventList, EventListSkeleton } from "@/components/events/event-list"
import { PageHeader } from "@/components/page-header"

export const metadata: Metadata = { title: "Events" }

export default function EventsPage() {
  return (
    <>
      <PageHeader title="Events" description="Every webhook that Postfly received, newest first." />
      {/* The list reads its filters from the address, which a page that is built ahead does
          not have yet. Until the browser has it, the bars stand in. */}
      <Suspense fallback={<EventListSkeleton />}>
        <EventList />
      </Suspense>
    </>
  )
}
