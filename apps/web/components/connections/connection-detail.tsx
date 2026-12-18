"use client"

import Link from "next/link"
import { useSearchParams } from "next/navigation"
import { useState } from "react"

import { Skeleton } from "@workspace/ui/components/skeleton"

import { DeleteConnection } from "@/components/connections/delete-connection"
import { EditConnection } from "@/components/connections/edit-connection"
import { useEndNames } from "@/components/connections/end-names"
import { EnabledStatus } from "@/components/enabled-status"
import { TEXT_LINK } from "@/components/guide-link"
import { LinkButton } from "@/components/link-button"
import { PageHeader } from "@/components/page-header"
import { Problem } from "@/components/problem"
import { Section } from "@/components/section"
import { Warning } from "@/components/warning"
import { apiProblem } from "@/lib/api/errors"
import { $api } from "@/lib/api/query"
import type { components } from "@/lib/api/schema"
import { connectionTitle } from "@/lib/connections/title"
import { shortId } from "@/lib/format"
import { connectionsPath, destinationPath, sourcePath } from "@/lib/navigation"

type Connection = components["schemas"]["ConnectionView"]

/** Gray bars in the place of the connection, until the API has answered. */
export function ConnectionDetailSkeleton() {
  return (
    <div role="status" aria-label="Loading the connection" className="grid gap-4">
      <div className="grid gap-2">
        <Skeleton className="h-6 w-40" />
        <Skeleton className="h-4 w-64 max-w-full" />
      </div>
      <Skeleton className="h-64 w-full" />
    </div>
  )
}

const BackToConnections = () => (
  <LinkButton href={connectionsPath()}>Back to the connections</LinkButton>
)

/**
 * The page of one connection: its settings, and the way to delete it. The address names the
 * connection: `/connections/view?id=...`.
 */
export function ConnectionDetail() {
  const id = useSearchParams().get("id")
  if (!id) {
    return (
      <div role="alert" className="flex flex-col items-start gap-3 text-sm">
        <p>This address names no connection.</p>
        <BackToConnections />
      </div>
    )
  }
  // A page of its own for every id: nothing that was typed for one stays for another.
  return <ConnectionOf key={id} id={id} />
}

function ConnectionOf({ id }: { id: string }) {
  const found = $api.useQuery("get", "/api/connections/{id}", { params: { path: { id } } })
  const connection = found.data

  // What the API refuses is not there any more, whatever an earlier answer said.
  if (connection === undefined || apiProblem(found.error)) {
    return found.isError ? (
      <Problem error={found.error} onRetry={() => void found.refetch()}>
        <BackToConnections />
      </Problem>
    ) : (
      <ConnectionDetailSkeleton />
    )
  }
  return <ConnectionPage connection={connection} />
}

function ConnectionPage({ connection }: { connection: Connection }) {
  const names = useEndNames(connection)
  const title = connectionTitle(connection, names)
  // How often the form of the settings started over. Each time it is a new form.
  const [forms, setForms] = useState(0)

  return (
    <>
      <PageHeader
        title={title}
        description={
          <span className="flex flex-wrap items-center gap-2">
            <EnabledStatus enabled={connection.enabled} />
            <span>
              From{" "}
              <Link href={sourcePath(connection.sourceId)} className={TEXT_LINK}>
                {names.source ?? shortId(connection.sourceId)}
              </Link>{" "}
              to{" "}
              <Link href={destinationPath(connection.destinationId)} className={TEXT_LINK}>
                {names.destination ?? shortId(connection.destinationId)}
              </Link>
            </span>
          </span>
        }
      />
      {connection.enabled ? null : (
        <Warning>
          The connection is disabled: the events of its source do not go to its destination through
          it. An event that arrives meanwhile gets no delivery from it. A replay sends it, once the
          connection is enabled again.
        </Warning>
      )}
      <Section title="Settings">
        <EditConnection
          key={forms}
          connection={connection}
          startOver={() => setForms((count) => count + 1)}
        />
      </Section>
      <Section
        title="Delete this connection"
        description={
          <>
            The source, the destination and the events stay. The deliveries of the connection go
            with it.
          </>
        }
      >
        <div>
          <DeleteConnection connection={connection} title={title} />
        </div>
      </Section>
    </>
  )
}
