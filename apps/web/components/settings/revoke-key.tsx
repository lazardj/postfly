"use client"

import { useQueryClient } from "@tanstack/react-query"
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
} from "@workspace/ui/components/alert-dialog"

import { messageOf } from "@/lib/api/errors"
import { $api } from "@/lib/api/query"
import { type ApiKey, revokedMessage } from "@/lib/settings/keys"

/**
 * The question before a key is revoked. It is not in the row of the key, whose button goes when
 * the key is revoked, so that it closes as it opened.
 */
export function RevokeKey({
  apiKey,
  open,
  onOpenChange,
}: {
  apiKey: ApiKey
  open: boolean
  onOpenChange: (open: boolean) => void
}) {
  const client = useQueryClient()
  const revoke = $api.useMutation("delete", "/api/api-keys/{id}", {
    onSuccess: () => {
      toast.success(revokedMessage(apiKey))
      onOpenChange(false)
    },
    // Also after a refusal: the list shows what the API has now.
    onSettled: () => void client.invalidateQueries({ queryKey: ["get", "/api/api-keys"] }),
  })

  return (
    <AlertDialog open={open} onOpenChange={onOpenChange}>
      <AlertDialogContent>
        <AlertDialogHeader>
          <AlertDialogTitle>Revoke {apiKey.name}?</AlertDialogTitle>
          <AlertDialogDescription>
            A program that sends it is refused from its next request on. Nothing makes the key work
            again: the list keeps it, with the time it was revoked at.
          </AlertDialogDescription>
        </AlertDialogHeader>
        {revoke.isError ? (
          <p role="alert" className="text-sm text-red-800 dark:text-red-300">
            {messageOf(revoke.error)}
          </p>
        ) : null}
        <AlertDialogFooter>
          <AlertDialogCancel>Cancel</AlertDialogCancel>
          <AlertDialogAction
            variant="destructive"
            // Until the question has closed, and not only until the answer is there.
            disabled={revoke.isPending || revoke.isSuccess}
            onClick={() => revoke.mutate({ params: { path: { id: apiKey.id } } })}
          >
            Revoke key
          </AlertDialogAction>
        </AlertDialogFooter>
      </AlertDialogContent>
    </AlertDialog>
  )
}
