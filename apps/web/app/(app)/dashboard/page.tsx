import type { Metadata } from "next"
import { Suspense } from "react"

import { ActivityOverview, ActivitySkeleton } from "@/components/dashboard/activity"
import { NowNumbers } from "@/components/dashboard/now-numbers"
import { PageHeader } from "@/components/page-header"
import { Section } from "@/components/section"

export const metadata: Metadata = { title: "Dashboard" }

export default function DashboardPage() {
  return (
    <>
      <PageHeader
        title="Dashboard"
        description="How the webhooks and their deliveries are doing."
      />
      <Section
        title="Deliveries right now"
        description="What waits to be sent, what is on its way, and what failed and waits for you."
      >
        <NowNumbers />
      </Section>
      {/* The activity reads its period from the address, which a page that is built ahead
          does not have yet. Until the browser has it, the bars stand in. */}
      <Suspense fallback={<ActivitySkeleton />}>
        <ActivityOverview />
      </Suspense>
    </>
  )
}
