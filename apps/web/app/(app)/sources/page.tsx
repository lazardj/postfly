import type { Metadata } from "next"

import { PageHeader } from "@/components/page-header"
import { NewSourceLink, SourceList } from "@/components/sources/source-list"

export const metadata: Metadata = { title: "Sources" }

export default function SourcesPage() {
  return (
    <>
      <PageHeader title="Sources" description="The addresses that webhooks are sent to.">
        <NewSourceLink />
      </PageHeader>
      <SourceList />
    </>
  )
}
