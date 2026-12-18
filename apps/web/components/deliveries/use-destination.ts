"use client"

import { $api } from "@/lib/api/query"
import type { components } from "@/lib/api/schema"
import { destinationIn } from "@/lib/deliveries/failed"

/**
 * A destination, once the API has said it: `null` if it has none with the id, `undefined`
 * until then. It asks the question of the page of the destination, so that a destination is
 * asked for once, by the list and by the question before a retry alike, and a destination that
 * is new since the page opened is asked for when it shows up.
 */
export function useDestination(
  id: string
): components["schemas"]["DestinationView"] | null | undefined {
  return destinationIn($api.useQuery("get", "/api/destinations/{id}", { params: { path: { id } } }))
}
