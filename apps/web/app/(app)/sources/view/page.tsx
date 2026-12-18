import type { Metadata } from "next"
import { Suspense } from "react"

import { SourceDetail, SourceDetailSkeleton } from "@/components/sources/source-detail"

export const metadata: Metadata = { title: "Source" }

export default function SourcePage() {
  return (
    // The page reads the id of its source from the address, which a page that is built ahead
    // does not have yet. Until the browser has it, the bars stand in.
    <Suspense fallback={<SourceDetailSkeleton />}>
      <SourceDetail />
    </Suspense>
  )
}
