import type { Metadata } from "next"

import { PageHeader } from "@/components/page-header"

export const metadata: Metadata = { title: "Destinations" }

export default function DestinationsPage() {
  return <PageHeader title="Destinations" description="The services that Postfly delivers to." />
}
