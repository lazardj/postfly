import type { Metadata } from "next"

import { PageHeader } from "@/components/page-header"

export const metadata: Metadata = { title: "Failed deliveries" }

export default function FailedDeliveriesPage() {
  return (
    <PageHeader
      title="Failed deliveries"
      description="The deliveries that failed and that nothing repeats, by destination."
    />
  )
}
