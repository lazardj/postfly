"use client"

import { useSearchParams } from "next/navigation"
import { useState } from "react"

import { Skeleton } from "@workspace/ui/components/skeleton"

import { EnabledStatus } from "@/components/enabled-status"
import { LinkButton } from "@/components/link-button"
import { PageHeader } from "@/components/page-header"
import { Problem } from "@/components/problem"
import { Section } from "@/components/section"
import { DeleteSource } from "@/components/sources/delete-source"
import { EditSource } from "@/components/sources/edit-source"
import { SendTo } from "@/components/sources/send-to"
import { lacksSecret, NoSecret } from "@/components/sources/source-status"
import { apiProblem } from "@/lib/api/errors"
import { $api } from "@/lib/api/query"
import { connectionsPath } from "@/lib/navigation"
import { verifierName } from "@/lib/sources/verifiers"

/** Gray bars in the place of the source, until the API has answered. */
export function SourceDetailSkeleton() {
  return (
    <div role="status" aria-label="Loading the source" className="grid gap-4">
      <div className="grid gap-2">
        <Skeleton className="h-6 w-40" />
        <Skeleton className="h-4 w-64 max-w-full" />
      </div>
      <Skeleton className="h-24 w-full" />
      <Skeleton className="h-64 w-full" />
    </div>
  )
}

const BackToSources = () => <LinkButton href="/sources">Back to the sources</LinkButton>

const WHAT_GOES_WITH_IT =
  "A deleted source takes its connections, its events and their deliveries with it."

/**
 * The page of one source: where its webhooks go, a request to try it with, its settings, and
 * the way to delete it. The address names the source: `/sources/view?id=...`.
 */
export function SourceDetail() {
  const id = useSearchParams().get("id")
  if (!id) {
    return (
      <div role="alert" className="flex flex-col items-start gap-3 text-sm">
        <p>This address names no source.</p>
        <BackToSources />
      </div>
    )
  }
  // A page of its own for every id: nothing that was typed for one source stays for another.
  return <SourceOf key={id} id={id} />
}

function SourceOf({ id }: { id: string }) {
  const found = $api.useQuery("get", "/api/sources/{id}", { params: { path: { id } } })
  const instance = $api.useQuery("get", "/api/instance")
  // How often the form of the settings started over. Each time it is a new form.
  const [forms, setForms] = useState(0)
  const source = found.data

  // What the API refuses is not there any more, whatever an earlier answer said: somebody
  // deleted the source.
  if (source === undefined || apiProblem(found.error)) {
    return found.isError ? (
      <Problem error={found.error} onRetry={() => void found.refetch()}>
        <BackToSources />
      </Problem>
    ) : (
      <SourceDetailSkeleton />
    )
  }

  return (
    <>
      <PageHeader
        title={source.name}
        description={
          <span className="inline-flex flex-wrap items-center gap-2">
            <EnabledStatus enabled={source.enabled} />
            {lacksSecret(source) ? <NoSecret /> : null}
            <span>Verifier: {verifierName(source.verifier)}</span>
          </span>
        }
      >
        <LinkButton href={`/events?source=${encodeURIComponent(source.id)}`}>Its events</LinkButton>
        <LinkButton href={connectionsPath({ source: source.id })}>Its connections</LinkButton>
      </PageHeader>
      <Section title="Where to send webhooks">
        <SendTo source={source} instance={instance} />
      </Section>
      <Section title="Settings">
        <EditSource key={forms} source={source} startOver={() => setForms((count) => count + 1)} />
      </Section>
      <Section title="Delete this source" description={WHAT_GOES_WITH_IT}>
        <div>
          <DeleteSource source={source} />
        </div>
      </Section>
    </>
  )
}
