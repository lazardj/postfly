import type { Metadata } from "next"

import { PageHeader } from "@/components/page-header"
import { NewSource } from "@/components/sources/new-source"

export const metadata: Metadata = { title: "New source" }

export default function NewSourcePage() {
  return (
    <>
      <PageHeader
        title="New source"
        description="A source gets a URL of its own. The webhooks of one sender go there."
      />
      <NewSource />
    </>
  )
}
