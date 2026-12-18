import type { Metadata } from "next"

import { FailedList } from "@/components/deliveries/failed-list"
import { GuideLink } from "@/components/guide-link"
import { LinkButton } from "@/components/link-button"
import { PageHeader } from "@/components/page-header"
import { FAILED_EVENTS_PATH } from "@/lib/deliveries/failed"
import { RETRY_GUIDE } from "@/lib/navigation"

export const metadata: Metadata = { title: "Failed deliveries" }

export default function FailedDeliveriesPage() {
  return (
    <>
      <PageHeader
        title="Failed deliveries"
        description={
          <>
            The deliveries that failed and that nothing repeats, by destination.{" "}
            <GuideLink href={RETRY_GUIDE}>What a retry sends</GuideLink>
          </>
        }
      >
        <LinkButton href={FAILED_EVENTS_PATH}>Events with a failed delivery</LinkButton>
      </PageHeader>
      <FailedList />
    </>
  )
}
