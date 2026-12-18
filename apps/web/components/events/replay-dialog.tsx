"use client"

import { RotateCcwIcon } from "lucide-react"
import Link from "next/link"
import { useId, useState } from "react"
import { toast } from "sonner"

import { Button } from "@workspace/ui/components/button"
import { Checkbox } from "@workspace/ui/components/checkbox"
import {
  Dialog,
  DialogClose,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
  DialogTrigger,
} from "@workspace/ui/components/dialog"
import { Skeleton } from "@workspace/ui/components/skeleton"

import { useEventRefresh } from "@/hooks/use-event-refresh"
import { messageOf } from "@/lib/api/errors"
import { $api } from "@/lib/api/query"
import { replayNote } from "@/lib/deliveries/story"

/**
 * The button that sends an event again, and the question that it asks first: through which
 * connections. A replay sends requests to other people's services, so it is asked for twice.
 *
 * The event goes through the enabled connections that its source has now, all of them unless
 * some are taken out here. The API holds each against its filter rules as they are now.
 */
export function ReplayDialog({ eventId, sourceId }: { eventId: string; sourceId: string }) {
  const form = useId()
  const [open, setOpen] = useState(false)
  // What was taken out, and not what is in: a connection that the list gets later is in.
  const [left, setLeft] = useState<ReadonlySet<string>>(new Set())
  const refresh = useEventRefresh(eventId)

  const connections = $api.useQuery("get", "/api/connections", {
    params: { query: { source: sourceId } },
  })
  const destinations = $api.useQuery("get", "/api/destinations")
  const replay = $api.useMutation("post", "/api/events/{id}/replay", {
    onSuccess: (stored) => {
      setOpen(false)
      toast.success(replayNote(stored.deliveries))
      refresh()
    },
  })

  const all = connections.data?.items
  const enabled = (all ?? []).filter((connection) => connection.enabled)
  const chosen = enabled.filter((connection) => !left.has(connection.id))
  const nameOf = (destinationId: string) =>
    destinations.data?.items.find((destination) => destination.id === destinationId)?.name

  return (
    <Dialog
      open={open}
      onOpenChange={(next) => {
        setOpen(next)
        if (next) {
          // A new question: with every connection in, without the answer to the last one,
          // and with the connections as they are now.
          setLeft(new Set())
          replay.reset()
          void connections.refetch()
        }
      }}
    >
      <DialogTrigger render={<Button />}>
        <RotateCcwIcon aria-hidden="true" />
        Replay
      </DialogTrigger>
      <DialogContent className="sm:max-w-md">
        <DialogHeader>
          <DialogTitle>Replay this event</DialogTitle>
          <DialogDescription>
            Postfly sends the event again, as if it had just arrived. What was sent before stays as
            it is.
          </DialogDescription>
        </DialogHeader>
        <form
          id={form}
          className="grid gap-3"
          onSubmit={(event) => {
            event.preventDefault()
            replay.mutate({
              params: { path: { id: eventId } },
              body: { connectionIds: chosen.map((connection) => connection.id) },
            })
          }}
        >
          {all === undefined ? (
            connections.isError ? (
              <p role="alert">{messageOf(connections.error)}</p>
            ) : (
              <div role="status" aria-label="Loading the connections" className="grid gap-2">
                <Skeleton className="h-5 w-3/4" />
                <Skeleton className="h-5 w-2/3" />
              </div>
            )
          ) : enabled.length === 0 ? (
            <p>
              The source of this event has no enabled connection, so there is nowhere to send the
              event. See{" "}
              <Link
                href="/connections"
                className="text-orange-700 underline-offset-4 hover:underline dark:text-orange-400"
              >
                Connections
              </Link>
              .
            </p>
          ) : (
            <fieldset className="grid gap-2">
              <legend className="mb-2 font-medium">Through these connections</legend>
              {all.map((connection) => {
                const destination = nameOf(connection.destinationId) ?? "…"
                return (
                  <label
                    key={connection.id}
                    className="flex items-center gap-2 has-disabled:text-muted-foreground"
                  >
                    <Checkbox
                      disabled={!connection.enabled}
                      checked={connection.enabled && !left.has(connection.id)}
                      onCheckedChange={(checked) => {
                        const next = new Set(left)
                        if (checked) {
                          next.delete(connection.id)
                        } else {
                          next.add(connection.id)
                        }
                        setLeft(next)
                      }}
                    />
                    <span className="wrap-anywhere">
                      {connection.name ? `${connection.name}, to ${destination}` : destination}
                    </span>
                    {connection.enabled ? null : (
                      <span className="text-xs text-muted-foreground">Disabled</span>
                    )}
                  </label>
                )
              })}
            </fieldset>
          )}
          {replay.isError ? (
            <p role="alert" className="text-red-800 dark:text-red-300">
              {messageOf(replay.error)}
            </p>
          ) : null}
        </form>
        <DialogFooter>
          <DialogClose render={<Button variant="outline" />}>Cancel</DialogClose>
          <Button
            type="submit"
            form={form}
            // Nothing to send while no connection is chosen, or while the answer is on its way.
            disabled={chosen.length === 0 || replay.isPending}
          >
            Replay
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  )
}
