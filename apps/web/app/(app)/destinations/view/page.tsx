import type { Metadata } from "next"
import { Suspense } from "react"

import {
  DestinationDetail,
  DestinationDetailSkeleton,
} from "@/components/destinations/destination-detail"

export const metadata: Metadata = { title: "Destination" }

export default function DestinationPage() {
  return (
    // The page reads the id of its destination from the address, which a page that is built
    // ahead does not have yet. Until the browser has it, the bars stand in.
    <Suspense fallback={<DestinationDetailSkeleton />}>
      <DestinationDetail />
    </Suspense>
  )
}
