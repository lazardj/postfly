import type { Metadata } from "next"
import { Suspense } from "react"

import { NewConnection, NewConnectionSkeleton } from "@/components/connections/new-connection"
import { PageHeader } from "@/components/page-header"

export const metadata: Metadata = { title: "New connection" }

export default function NewConnectionPage() {
  return (
    <>
      <PageHeader
        title="New connection"
        description="A connection sends the events of a source to a destination."
      />
      {/* The form starts with the source and the destination that the address names, which a
          page that is built ahead does not have yet. Until the browser has it, the bars stand
          in. */}
      <Suspense fallback={<NewConnectionSkeleton />}>
        <NewConnection />
      </Suspense>
    </>
  )
}
