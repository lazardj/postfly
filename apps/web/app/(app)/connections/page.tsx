import type { Metadata } from "next"
import { Suspense } from "react"

import {
  ConnectionList,
  ConnectionListSkeleton,
  NewConnectionHere,
  NewConnectionLink,
} from "@/components/connections/connection-list"
import { PageHeader } from "@/components/page-header"

export const metadata: Metadata = { title: "Connections" }

export default function ConnectionsPage() {
  return (
    <>
      <PageHeader
        title="Connections"
        description="Which source is delivered to which destination, and under which rules."
      >
        {/* The link and the list read what the list is narrowed to from the address, which a
            page that is built ahead does not have yet. */}
        <Suspense fallback={<NewConnectionLink />}>
          <NewConnectionHere />
        </Suspense>
      </PageHeader>
      <Suspense fallback={<ConnectionListSkeleton />}>
        <ConnectionList />
      </Suspense>
    </>
  )
}
