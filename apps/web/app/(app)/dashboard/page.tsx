import type { Metadata } from "next"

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
    </>
  )
}
