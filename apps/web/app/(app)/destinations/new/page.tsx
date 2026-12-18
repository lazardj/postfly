import type { Metadata } from "next"

import { NewDestination } from "@/components/destinations/new-destination"
import { PageHeader } from "@/components/page-header"

export const metadata: Metadata = { title: "New destination" }

export default function NewDestinationPage() {
  return (
    <>
      <PageHeader
        title="New destination"
        description="A destination is a URL that Postfly sends events to. A connection says which."
      />
      <NewDestination />
    </>
  )
}
