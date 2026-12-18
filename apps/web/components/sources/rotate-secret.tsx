"use client"

import { useQueryClient } from "@tanstack/react-query"
import { useState } from "react"

import { Button } from "@workspace/ui/components/button"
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

import { CodeBlock } from "@/components/code-block"
import { messageOf } from "@/lib/api/errors"
import { $api } from "@/lib/api/query"
import type { components } from "@/lib/api/schema"

type Source = components["schemas"]["SourceView"]

/**
 * The button that lets Postfly make a secret for a source, and the question that it asks
 * first: a new secret puts the old one out of use at once.
 *
 * The answer is the one place where the API shows a secret. It is on the screen until the
 * question is closed, and kept nowhere after that.
 */
export function RotateSecret({ source }: { source: Source }) {
  const client = useQueryClient()
  const [open, setOpen] = useState(false)
  const rotate = $api.useMutation("post", "/api/sources/{id}/rotate-secret", {
    // Not kept after the question is closed: the answer has the secret.
    gcTime: 0,
    onSuccess: () => {
      // What the page shows of the source is asked for again. It never has the secret.
      void client.invalidateQueries({ queryKey: ["get", "/api/sources"] })
      void client.invalidateQueries({ queryKey: ["get", "/api/sources/{id}"] })
    },
  })
  const secret = rotate.data?.secret

  return (
    <Dialog
      open={open}
      // A click next to the question must not lose a secret that is shown only now.
      disablePointerDismissal
      onOpenChange={(next) => {
        setOpen(next)
        // A new question starts without the answer to the last one, and a closed one keeps
        // nothing.
        rotate.reset()
      }}
    >
      <DialogTrigger render={<Button type="button" variant="outline" />}>
        Make a secret
      </DialogTrigger>
      {secret === undefined ? (
        <DialogContent className="sm:max-w-md">
          <DialogHeader>
            <DialogTitle>Make a new secret</DialogTitle>
            <DialogDescription>
              Postfly makes a secret for this source and shows it once.
              {source.secretSet ? (
                <>
                  {" "}
                  The secret that the source has now stops working at once: webhooks that are signed
                  with it are refused.
                </>
              ) : null}
            </DialogDescription>
          </DialogHeader>
          {rotate.isError ? (
            <p role="alert" className="text-sm text-red-800 dark:text-red-300">
              {messageOf(rotate.error)}
            </p>
          ) : null}
          <DialogFooter>
            <DialogClose render={<Button variant="outline" />}>Cancel</DialogClose>
            <Button
              disabled={rotate.isPending}
              onClick={() => rotate.mutate({ params: { path: { id: source.id } } })}
            >
              Make a secret
            </Button>
          </DialogFooter>
        </DialogContent>
      ) : (
        <DialogContent className="sm:max-w-md" showCloseButton={false}>
          <DialogHeader>
            <DialogTitle>The new secret</DialogTitle>
            <DialogDescription>
              Copy it now and give it to the sender. Postfly does not show it again.
            </DialogDescription>
          </DialogHeader>
          <CodeBlock label="The new secret" what="the secret" text={secret} wrapped />
          <DialogFooter>
            <DialogClose render={<Button />}>Done</DialogClose>
          </DialogFooter>
        </DialogContent>
      )}
    </Dialog>
  )
}
