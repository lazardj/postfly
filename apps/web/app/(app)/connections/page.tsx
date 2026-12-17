import type { Metadata } from "next"

import { PageHeader } from "@/components/page-header"

export const metadata: Metadata = { title: "Connections" }

export default function ConnectionsPage() {
  return (
    <PageHeader
      title="Connections"
      description="Which source is delivered to which destination, and under which rules."
    />
  )
}
