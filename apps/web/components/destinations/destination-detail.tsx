"use client"

import Link from "next/link"
import { useSearchParams } from "next/navigation"
import { useState } from "react"

import { Skeleton } from "@workspace/ui/components/skeleton"

import { DeleteDestination } from "@/components/destinations/delete-destination"
import { DestinationStatus } from "@/components/destinations/destination-status"
import { EditDestination } from "@/components/destinations/edit-destination"
import { PauseDestination } from "@/components/destinations/pause-destination"
import { TestDestination } from "@/components/destinations/test-destination"
import { GuideLink, TEXT_LINK } from "@/components/guide-link"
import { LinkButton } from "@/components/link-button"
import { PageHeader } from "@/components/page-header"
import { Problem } from "@/components/problem"
import { Section } from "@/components/section"
import { Warning } from "@/components/warning"
import { apiProblem } from "@/lib/api/errors"
import { $api } from "@/lib/api/query"
import { connectionsPath, TEST_REQUEST_GUIDE } from "@/lib/navigation"

/** Gray bars in the place of the destination, until the API has answered. */
export function DestinationDetailSkeleton() {
  return (
    <div role="status" aria-label="Loading the destination" className="grid gap-4">
      <div className="grid gap-2">
        <Skeleton className="h-6 w-40" />
        <Skeleton className="h-4 w-64 max-w-full" />
      </div>
      <Skeleton className="h-16 w-full" />
      <Skeleton className="h-64 w-full" />
    </div>
  )
}

const BackToDestinations = () => (
  <LinkButton href="/destinations">Back to the destinations</LinkButton>
)

/**
 * The page of one destination: a test request, its settings, a pause, and the way to delete
 * it. The address names the destination: `/destinations/view?id=...`.
 */
export function DestinationDetail() {
  const id = useSearchParams().get("id")
  if (!id) {
    return (
      <div role="alert" className="flex flex-col items-start gap-3 text-sm">
        <p>This address names no destination.</p>
        <BackToDestinations />
      </div>
    )
  }
  // A page of its own for every id: nothing that was typed for one stays for another.
  return <DestinationOf key={id} id={id} />
}

function DestinationOf({ id }: { id: string }) {
  const found = $api.useQuery("get", "/api/destinations/{id}", { params: { path: { id } } })
  // How often the form of the settings started over. Each time it is a new form.
  const [forms, setForms] = useState(0)
  const destination = found.data

  // What the API refuses is not there any more, whatever an earlier answer said.
  if (destination === undefined || apiProblem(found.error)) {
    return found.isError ? (
      <Problem error={found.error} onRetry={() => void found.refetch()}>
        <BackToDestinations />
      </Problem>
    ) : (
      <DestinationDetailSkeleton />
    )
  }

  return (
    <>
      <PageHeader
        title={destination.name}
        description={
          <span className="flex flex-wrap items-center gap-2">
            <DestinationStatus paused={destination.paused} />
            {/* A line that does not wrap counts with all of its length for the width of the
                header, so a long URL is cut off at a width that fits a phone. */}
            <code
              className="max-w-60 truncate font-mono text-xs sm:max-w-md"
              title={destination.url}
            >
              {destination.url}
            </code>
          </span>
        }
      >
        <LinkButton href={connectionsPath({ destination: destination.id })}>
          Its connections
        </LinkButton>
        <PauseDestination destination={destination} />
      </PageHeader>
      {destination.paused ? (
        <Warning>
          The destination is paused: nothing is sent to it, and its deliveries wait. They are sent
          when it is resumed.
        </Warning>
      ) : null}
      <Section
        title="Send a test request"
        description={
          <>
            Postfly sends a request that carries no event, as it sends a delivery: with the headers
            of the destination, signed if it has a signing secret, and within its timeout. It goes
            to the destination as it is saved, also while it is paused. See{" "}
            <GuideLink href={TEST_REQUEST_GUIDE}>what a test request is</GuideLink>.
          </>
        }
      >
        <TestDestination destination={destination} />
      </Section>
      <Section title="Settings">
        <EditDestination
          key={forms}
          destination={destination}
          startOver={() => setForms((count) => count + 1)}
        />
      </Section>
      <Section
        title="Delete this destination"
        description={
          <>
            A destination that a connection uses cannot be deleted. Delete{" "}
            <Link href={connectionsPath({ destination: destination.id })} className={TEXT_LINK}>
              its connections
            </Link>{" "}
            first.
          </>
        }
      >
        <div>
          <DeleteDestination destination={destination} />
        </div>
      </Section>
    </>
  )
}
