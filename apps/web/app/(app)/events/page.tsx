import type { Metadata } from "next"

import { PageHeader } from "@/components/page-header"

export const metadata: Metadata = { title: "Events" }

export default function EventsPage() {
  return (
    <PageHeader title="Events" description="Every webhook that Postfly received, newest first." />
  )
}
