import type { Metadata } from "next"
import { Suspense } from "react"

import {
  ConnectionDetail,
  ConnectionDetailSkeleton,
} from "@/components/connections/connection-detail"

export const metadata: Metadata = { title: "Connection" }

export default function ConnectionPage() {
  return (
    // The page reads the id of its connection from the address, which a page that is built
    // ahead does not have yet. Until the browser has it, the bars stand in.
    <Suspense fallback={<ConnectionDetailSkeleton />}>
      <ConnectionDetail />
    </Suspense>
  )
}
