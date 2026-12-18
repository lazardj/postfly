"use client"

import { $api } from "@/lib/api/query"
import type { components } from "@/lib/api/schema"
import type { EndNames } from "@/lib/connections/title"

type Connection = components["schemas"]["ConnectionView"]

/**
 * The names of the source and the destination of a connection, once the API has said them. It
 * asks the questions of their pages, so that the page of the connection and its breadcrumbs ask
 * each once.
 */
export function useEndNames(connection: Pick<Connection, "sourceId" | "destinationId">): EndNames {
  const source = $api.useQuery("get", "/api/sources/{id}", {
    params: { path: { id: connection.sourceId } },
  })
  const destination = $api.useQuery("get", "/api/destinations/{id}", {
    params: { path: { id: connection.destinationId } },
  })
  return {
    source: source.data && !source.isError ? source.data.name : undefined,
    destination: destination.data && !destination.isError ? destination.data.name : undefined,
  }
}
