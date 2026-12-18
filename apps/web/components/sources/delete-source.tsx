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

type Source = components["schemas"]["SourceView"]

/** What a deleted source takes with it, so those answers of the API are asked for again. */
const GONE_WITH_IT = ["/api/sources", "/api/connections", "/api/events", "/api/stats"] as const

/**
 * The button that deletes a source, and the question that it asks first: the source takes
 * its connections, its events and their deliveries with it, and nothing brings them back.
 */
export function DeleteSource({ source }: { source: Source }) {
  const router = useRouter()
  const client = useQueryClient()
  const [open, setOpen] = useState(false)
  const remove = $api.useMutation("delete", "/api/sources/{id}", {
    onSuccess: () => {
      for (const path of GONE_WITH_IT) {
        void client.invalidateQueries({ queryKey: ["get", path] })
      }
      toast.success(`${source.name} is deleted.`)
      router.push("/sources")
    },
  })

  // The page of the source is there until the list has taken its place. What the cache has of
  // the source goes when the page does, so that nothing asks for a source that is gone.
  const deleted = useRef(false)
  useEffect(() => {
    deleted.current = remove.isSuccess
  }, [remove.isSuccess])
  const id = source.id
  useEffect(
    () => () => {
      if (deleted.current) {
        const key = $api.queryOptions("get", "/api/sources/{id}", { params: { path: { id } } })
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
        Delete source
      </AlertDialogTrigger>
      <AlertDialogContent>
        <AlertDialogHeader>
          <AlertDialogTitle>Delete {source.name}?</AlertDialogTitle>
          <AlertDialogDescription>
            Its connections, its events and their deliveries are deleted with it, and its URL stops
            working. Nothing brings them back.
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
            // Until the list of sources is there, and not only until the answer is.
            disabled={remove.isPending || remove.isSuccess}
            onClick={() => remove.mutate({ params: { path: { id: source.id } } })}
          >
            Delete source
          </AlertDialogAction>
        </AlertDialogFooter>
      </AlertDialogContent>
    </AlertDialog>
  )
}
