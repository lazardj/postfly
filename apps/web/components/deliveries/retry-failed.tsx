"use client"

import { useQueryClient } from "@tanstack/react-query"
import { useState } from "react"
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
import { Field, FieldLabel } from "@workspace/ui/components/field"

import { Choose } from "@/components/choose"
import type { AtDestination } from "@/components/deliveries/failed-columns"
import { useDestination } from "@/components/deliveries/use-destination"
import { Warning } from "@/components/warning"
import { messageOf } from "@/lib/api/errors"
import { $api } from "@/lib/api/query"
import {
  bulkRetryOf,
  calledBy,
  RETRY_RANGES,
  type RetryRange,
  retriedMessage,
} from "@/lib/deliveries/failed"

/**
 * The question before the failed deliveries to a destination are retried: all of them, or
 * those of the last while. It is not in the row of the destination, so that it stays while it
 * is asked, also when the row goes because the deliveries were retried elsewhere.
 */
export function RetryFailed({
  failed,
  open,
  onOpenChange,
}: {
  failed: AtDestination
  open: boolean
  onOpenChange: (open: boolean) => void
}) {
  const id = failed.destinationId
  const destination = useDestination(id)
  const name = calledBy(destination, id)
  const client = useQueryClient()
  const [range, setRange] = useState<RetryRange>("all")
  const retry = $api.useMutation("post", "/api/deliveries/bulk-retry", {
    // Also after a refusal: the API refuses a destination that is gone, and the list should
    // show that. The sidebar has the number too.
    onSettled: () => void client.invalidateQueries({ queryKey: ["get", "/api/stats"] }),
  })

  const send = () => {
    // The clock is read when the button is clicked, as a range reaches back from then.
    retry.mutate(
      { body: bulkRetryOf(id, range, Date.now()) },
      {
        onSuccess: ({ retried }) => {
          const message = retriedMessage(retried, name, range)
          if (retried === 0) {
            toast.info(message)
          } else {
            toast.success(message)
          }
          onOpenChange(false)
        },
      }
    )
  }

  return (
    <AlertDialog open={open} onOpenChange={onOpenChange}>
      <AlertDialogContent>
        <AlertDialogHeader>
          <AlertDialogTitle>Retry the failed deliveries to {name}?</AlertDialogTitle>
          <AlertDialogDescription>
            Each one is sent again as a new delivery, with every attempt of the retry policy of its
            connection. The ones that failed stay as they are, and one that was sent again already
            is left out.
          </AlertDialogDescription>
        </AlertDialogHeader>
        <Field>
          <FieldLabel htmlFor="retry-range">Which ones</FieldLabel>
          <Choose
            id="retry-range"
            choices={RETRY_RANGES}
            value={range}
            onChange={(value) => setRange(value as RetryRange)}
            className="sm:w-full"
          />
        </Field>
        {destination?.paused ? (
          <Warning>{name} is paused. What is retried waits until it is resumed.</Warning>
        ) : null}
        {retry.isError ? (
          <p role="alert" className="text-sm text-red-800 dark:text-red-300">
            {messageOf(retry.error)}
          </p>
        ) : null}
        <AlertDialogFooter>
          <AlertDialogCancel>Cancel</AlertDialogCancel>
          <AlertDialogAction
            // Until the question has closed, and not only until the answer is there.
            disabled={retry.isPending || retry.isSuccess}
            onClick={send}
          >
            Retry
          </AlertDialogAction>
        </AlertDialogFooter>
      </AlertDialogContent>
    </AlertDialog>
  )
}
