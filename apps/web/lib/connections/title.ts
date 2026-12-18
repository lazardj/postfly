import type { components } from "../api/schema"
import { shortId } from "../format"

type Connection = components["schemas"]["ConnectionView"]

/** The names of the source and the destination of a connection, once the API has said them. */
export interface EndNames {
  source?: string
  destination?: string
}

/**
 * What a connection is called: its name, or else where it goes from and to. An end whose name
 * the API has not said is called by its short id.
 */
export function connectionTitle(
  connection: Pick<Connection, "name" | "sourceId" | "destinationId">,
  names: EndNames
): string {
  const source = names.source ?? shortId(connection.sourceId)
  const destination = names.destination ?? shortId(connection.destinationId)
  return connection.name ?? `${source} → ${destination}`
}

/** Which events a connection passes on, by its number of filter rules. */
export function filterSummary(rules: number): string {
  if (rules === 0) {
    return "All events"
  }
  return rules === 1 ? "1 rule" : `${rules} rules`
}
