"use client"

import { useQueryClient } from "@tanstack/react-query"
import { useRouter } from "next/navigation"
import { useEffect, useRef, useState } from "react"
import { toast } from "sonner"

import {
  AlertDialog,
  AlertDialogAction,
  AlertDialogCancel,
  AlertDialogContent,
  AlertDialogDescription,
  AlertDialogFooter,
  AlertDialogHeader,
  AlertDialogTitle,
  AlertDialogTrigger,
} from "@workspace/ui/components/alert-dialog"
import { Button } from "@workspace/ui/components/button"

import { messageOf } from "@/lib/api/errors"
import { $api } from "@/lib/api/query"
import type { components } from "@/lib/api/schema"
import { connectionsPath } from "@/lib/navigation"

type Connection = components["schemas"]["ConnectionView"]

/**
 * What a deleted connection takes with it, so those answers of the API are asked for again: its
 * deliveries, which the events show and the stats count.
 */
const GONE_WITH_IT = ["/api/connections", "/api/events", "/api/stats"] as const

/**
 * The button that deletes a connection, and the question that it asks first: the connection
 * takes its deliveries with it, and nothing brings them back.
 *
 * @param title what the connection is called
 */
export function DeleteConnection({ connection, title }: { connection: Connection; title: string }) {
  const router = useRouter()
  const client = useQueryClient()
  const [open, setOpen] = useState(false)
  const remove = $api.useMutation("delete", "/api/connections/{id}", {
    onSuccess: () => {
      for (const path of GONE_WITH_IT) {
        void client.invalidateQueries({ queryKey: ["get", path] })
      }
      toast.success(`${title} is deleted.`)
      router.push(connectionsPath())
    },
  })

  // The page of the connection is there until the list has taken its place. What the cache has
  // of the connection goes when the page does, so that nothing asks for one that is gone.
  const deleted = useRef(false)
  useEffect(() => {
    deleted.current = remove.isSuccess
  }, [remove.isSuccess])
  const id = connection.id
  useEffect(
    () => () => {
      if (deleted.current) {
        const key = $api.queryOptions("get", "/api/connections/{id}", { params: { path: { id } } })
        client.removeQueries({ queryKey: key.queryKey })
      }
    },
    [client, id]
  )

  return (
    <AlertDialog
      open={open}
      onOpenChange={(next) => {
        setOpen(next)
        if (next) {
          remove.reset()
        }
      }}
    >
      <AlertDialogTrigger render={<Button variant="destructive" />}>
        Delete connection
      </AlertDialogTrigger>
      <AlertDialogContent>
        <AlertDialogHeader>
          <AlertDialogTitle>Delete {title}?</AlertDialogTitle>
          <AlertDialogDescription>
            Its deliveries are deleted with it, also those that wait for another try: those are not
            tried again. The events stay, and nothing brings the deliveries back.
          </AlertDialogDescription>
        </AlertDialogHeader>
        {remove.isError ? (
          <p role="alert" className="text-sm text-red-800 dark:text-red-300">
            {messageOf(remove.error)}
          </p>
        ) : null}
        <AlertDialogFooter>
          <AlertDialogCancel>Cancel</AlertDialogCancel>
          <AlertDialogAction
            variant="destructive"
            // Until the list of connections is there, and not only until the answer is.
            disabled={remove.isPending || remove.isSuccess}
            onClick={() => remove.mutate({ params: { path: { id: connection.id } } })}
          >
            Delete connection
          </AlertDialogAction>
        </AlertDialogFooter>
      </AlertDialogContent>
    </AlertDialog>
  )
}
