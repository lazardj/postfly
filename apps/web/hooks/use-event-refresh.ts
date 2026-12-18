"use client"

import { useQueryClient } from "@tanstack/react-query"
import { useCallback } from "react"

import { $api } from "@/lib/api/query"

/**
 * The way to ask the API again for an event after something was sent again: for the event, and
 * for the number of failed deliveries in the sidebar, which a retry and a replay both change.
 */
export function useEventRefresh(eventId: string): () => void {
  const client = useQueryClient()
  return useCallback(() => {
    const event = $api.queryOptions("get", "/api/events/{id}", {
      params: { path: { id: eventId } },
    })
    void client.invalidateQueries({ queryKey: event.queryKey })
    void client.invalidateQueries({ queryKey: ["get", "/api/stats"] })
  }, [client, eventId])
}
