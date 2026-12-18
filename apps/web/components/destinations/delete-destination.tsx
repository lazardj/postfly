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

type Destination = components["schemas"]["DestinationView"]

/**
 * The button that deletes a destination, and the question that it asks first. The API refuses
 * to delete a destination that a connection uses, and its words are shown then.
 */
export function DeleteDestination({ destination }: { destination: Destination }) {
  const router = useRouter()
  const client = useQueryClient()
  const [open, setOpen] = useState(false)
  const remove = $api.useMutation("delete", "/api/destinations/{id}", {
    onSuccess: () => {
      void client.invalidateQueries({ queryKey: ["get", "/api/destinations"] })
      toast.success(`${destination.name} is deleted.`)
      router.push("/destinations")
    },
  })

  // The page of the destination is there until the list has taken its place. What the cache
  // has of the destination goes when the page does, so that nothing asks for one that is gone.
  const deleted = useRef(false)
  useEffect(() => {
    deleted.current = remove.isSuccess
  }, [remove.isSuccess])
  const id = destination.id
  useEffect(
    () => () => {
      if (deleted.current) {
        const key = $api.queryOptions("get", "/api/destinations/{id}", {
          params: { path: { id } },
        })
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
        Delete destination
      </AlertDialogTrigger>
      <AlertDialogContent>
        <AlertDialogHeader>
          <AlertDialogTitle>Delete {destination.name}?</AlertDialogTitle>
          <AlertDialogDescription>
            Its settings, its headers and its signing secret are deleted with it. Nothing brings
            them back.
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
            // Until the list of destinations is there, and not only until the answer is.
            disabled={remove.isPending || remove.isSuccess}
            onClick={() => remove.mutate({ params: { path: { id: destination.id } } })}
          >
            Delete destination
          </AlertDialogAction>
        </AlertDialogFooter>
      </AlertDialogContent>
    </AlertDialog>
  )
}
