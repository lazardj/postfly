"use client"

import { useQueryClient } from "@tanstack/react-query"
import { PauseIcon, PlayIcon } from "lucide-react"
import { toast } from "sonner"

import { Button } from "@workspace/ui/components/button"

import { messageOf } from "@/lib/api/errors"
import { $api } from "@/lib/api/query"
import type { components } from "@/lib/api/schema"

type Destination = components["schemas"]["DestinationView"]

/**
 * The button that pauses a destination, or resumes it. Nothing is sent to a paused
 * destination: its deliveries wait, and they are sent when it is resumed. Neither asks first:
 * the other button undoes it.
 */
export function PauseDestination({ destination }: { destination: Destination }) {
  const client = useQueryClient()
  const done = (changed: Destination, what: string) => {
    const one = $api.queryOptions("get", "/api/destinations/{id}", {
      params: { path: { id: changed.id } },
    })
    client.setQueryData(one.queryKey, changed)
    // The list, and what the page of an event says about deliveries that wait.
    void client.invalidateQueries({ queryKey: ["get", "/api/destinations"] })
    toast.success(`${changed.name} is ${what}.`)
  }
  const failed = (error: unknown) => toast.error(messageOf(error))
  const pause = $api.useMutation("post", "/api/destinations/{id}/pause", {
    onSuccess: (changed) => done(changed, "paused"),
    onError: failed,
  })
  const resume = $api.useMutation("post", "/api/destinations/{id}/resume", {
    onSuccess: (changed) => done(changed, "resumed"),
    onError: failed,
  })
  const busy = pause.isPending || resume.isPending
  const which = { params: { path: { id: destination.id } } }

  return destination.paused ? (
    <Button variant="outline" size="sm" disabled={busy} onClick={() => resume.mutate(which)}>
      <PlayIcon aria-hidden="true" />
      Resume
    </Button>
  ) : (
    <Button variant="outline" size="sm" disabled={busy} onClick={() => pause.mutate(which)}>
      <PauseIcon aria-hidden="true" />
      Pause
    </Button>
  )
}
