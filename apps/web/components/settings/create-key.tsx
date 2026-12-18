"use client"

import { useQueryClient } from "@tanstack/react-query"
import { useId, useState } from "react"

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
import { Field, FieldError, FieldLabel } from "@workspace/ui/components/field"
import { Input } from "@workspace/ui/components/input"

import { CodeBlock } from "@/components/code-block"
import { SubmitButton } from "@/components/submit-button"
import { fieldOf, messageOf } from "@/lib/api/errors"
import { $api } from "@/lib/api/query"
import { headerOf } from "@/lib/settings/keys"

/**
 * The button that creates an API key, and the form that names it. The answer is the one place
 * where the API shows a key. It is on the screen until the question is closed, and kept nowhere
 * after that.
 */
export function CreateKey() {
  const id = useId()
  const client = useQueryClient()
  const [open, setOpen] = useState(false)
  const [name, setName] = useState("")
  const create = $api.useMutation("post", "/api/api-keys", {
    // Not kept after the question is closed: the answer has the key.
    gcTime: 0,
    // The list never has the key itself.
    onSuccess: () => void client.invalidateQueries({ queryKey: ["get", "/api/api-keys"] }),
  })
  const created = create.data
  const refused = create.isError ? messageOf(create.error) : undefined
  const atName = create.isError && fieldOf(create.error) === "name"

  return (
    <Dialog
      open={open}
      // A click next to the question must not lose a key that is shown only now.
      disablePointerDismissal
      onOpenChange={(next) => {
        setOpen(next)
        // A new question starts with an empty form and without the answer to the last one, and
        // a closed one keeps nothing.
        setName("")
        create.reset()
      }}
    >
      <DialogTrigger render={<Button />}>Create API key</DialogTrigger>
      {created === undefined ? (
        <DialogContent className="sm:max-w-md">
          <form
            className="grid gap-4"
            onSubmit={(event) => {
              event.preventDefault()
              create.mutate({ body: { name } })
            }}
          >
            <DialogHeader>
              <DialogTitle>Create an API key</DialogTitle>
              <DialogDescription>
                Postfly makes a key and shows it once. A program that sends it can do what you can
                do, except manage the keys.
              </DialogDescription>
            </DialogHeader>
            <Field data-invalid={atName || undefined}>
              <FieldLabel htmlFor={`${id}-name`}>Name</FieldLabel>
              <Input
                id={`${id}-name`}
                value={name}
                onChange={(event) => setName(event.target.value)}
                placeholder="deploy script"
                aria-invalid={atName || undefined}
              />
              <FieldError>{atName ? refused : undefined}</FieldError>
            </Field>
            {/* What the API says about something that the field does not stand for. */}
            {refused !== undefined && !atName ? <FieldError>{refused}</FieldError> : null}
            <DialogFooter>
              <DialogClose render={<Button type="button" variant="outline" />}>Cancel</DialogClose>
              <SubmitButton busy={create.isPending}>Create key</SubmitButton>
            </DialogFooter>
          </form>
        </DialogContent>
      ) : (
        <DialogContent className="sm:max-w-md" showCloseButton={false}>
          <DialogHeader>
            <DialogTitle>The new API key</DialogTitle>
            <DialogDescription>
              Copy it now and keep it where {created.name} can read it. Postfly does not show it
              again.
            </DialogDescription>
          </DialogHeader>
          <CodeBlock label="The new API key" what="the key" text={created.key} wrapped />
          <p className="text-sm text-muted-foreground">
            A program sends it with every request, in the header{" "}
            <code className="font-mono text-xs">{headerOf("<key>")}</code>.
          </p>
          <DialogFooter>
            <DialogClose render={<Button />}>Done</DialogClose>
          </DialogFooter>
        </DialogContent>
      )}
    </Dialog>
  )
}
