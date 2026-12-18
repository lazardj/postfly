"use client"

import { useQueryClient } from "@tanstack/react-query"
import { useRouter } from "next/navigation"
import { useState } from "react"
import { toast } from "sonner"

import { FieldError } from "@workspace/ui/components/field"

import { LinkButton } from "@/components/link-button"
import { SourceFields } from "@/components/sources/source-fields"
import { SubmitButton } from "@/components/submit-button"
import { fieldOf, messageOf } from "@/lib/api/errors"
import { $api } from "@/lib/api/query"
import { sourcePath } from "@/lib/navigation"
import { hasPlace, NEW_SOURCE, newSource } from "@/lib/sources/form"

/**
 * The form that creates a source. What it sends is what was typed, and what the API says
 * about it is shown. The source that it made is then on a page of its own, with its URL.
 */
export function NewSource() {
  const router = useRouter()
  const client = useQueryClient()
  const [form, setForm] = useState(NEW_SOURCE)
  const create = $api.useMutation("post", "/api/sources", {
    // Not kept when the form is gone: the request can have a secret.
    gcTime: 0,
    onSuccess: (source) => {
      void client.invalidateQueries({ queryKey: ["get", "/api/sources"] })
      toast.success(`${source.name} is created.`)
      router.push(sourcePath(source.id))
    },
  })

  return (
    <form
      className="grid max-w-2xl gap-6"
      onSubmit={(event) => {
        event.preventDefault()
        create.mutate({ body: newSource(form) })
      }}
    >
      <SourceFields
        form={form}
        onChange={(change) => setForm({ ...form, ...change })}
        error={create.error}
      />
      {/* What the API says about something that no field on the screen stands for. */}
      {create.isError && !hasPlace(form, fieldOf(create.error)) ? (
        <FieldError>{messageOf(create.error)}</FieldError>
      ) : null}
      <div className="flex flex-wrap gap-2">
        {/* Until the page of the new source is there, and not only until the answer is. */}
        <SubmitButton busy={create.isPending || create.isSuccess}>Create source</SubmitButton>
        <LinkButton href="/sources" size="default">
          Cancel
        </LinkButton>
      </div>
    </form>
  )
}
