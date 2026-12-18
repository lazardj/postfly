"use client"

import { useQueryClient } from "@tanstack/react-query"
import { useState } from "react"
import { toast } from "sonner"

import { Button } from "@workspace/ui/components/button"
import { FieldError } from "@workspace/ui/components/field"

import { RotateSecret } from "@/components/sources/rotate-secret"
import { SourceFields } from "@/components/sources/source-fields"
import { SubmitButton } from "@/components/submit-button"
import { fieldOf, messageOf } from "@/lib/api/errors"
import { $api } from "@/lib/api/query"
import type { components } from "@/lib/api/schema"
import { changesNothing, formOf, hasPlace, sourceChange, type SourceForm } from "@/lib/sources/form"

type Source = components["schemas"]["SourceView"]

/** What was typed into the form, and the source as it was when the typing began. */
interface Draft {
  before: Source
  form: SourceForm
}

/**
 * The settings of a source as a form. It shows the source as it is until something is typed,
 * and sends the fields that were changed and no others (`sourceChange`).
 *
 * @param startOver puts a new form in the place of this one. That is how the form ends, when
 *     it is saved and when what was typed is taken back: nothing of what was typed, such as a
 *     secret, stays in the memory of the page then, as it would with a form that only
 *     empties its fields.
 */
export function EditSource({ source, startOver }: { source: Source; startOver: () => void }) {
  const client = useQueryClient()
  const [draft, setDraft] = useState<Draft | null>(null)
  const before = draft?.before ?? source
  const form = draft?.form ?? formOf(source)
  const change = sourceChange(form, before)
  const save = $api.useMutation("patch", "/api/sources/{id}", {
    // Not kept when the form is gone: the request can have a secret.
    gcTime: 0,
    onSuccess: (saved) => {
      const one = $api.queryOptions("get", "/api/sources/{id}", {
        params: { path: { id: saved.id } },
      })
      client.setQueryData(one.queryKey, saved)
      void client.invalidateQueries({ queryKey: ["get", "/api/sources"] })
      toast.success("The changes are saved.")
      // The new form shows the source as the API has it now, and no secret.
      startOver()
    },
  })

  return (
    <form
      className="grid max-w-2xl gap-6"
      onSubmit={(event) => {
        event.preventDefault()
        save.mutate({ params: { path: { id: source.id } }, body: change })
      }}
    >
      <SourceFields
        form={form}
        source={source}
        onChange={(typed) => setDraft({ before, form: { ...form, ...typed } })}
        error={save.error}
        secretAction={<RotateSecret source={source} />}
      />
      {save.isError && !hasPlace(form, fieldOf(save.error)) ? (
        <FieldError>{messageOf(save.error)}</FieldError>
      ) : null}
      <div className="flex flex-wrap gap-2">
        <SubmitButton disabled={changesNothing(change)} busy={save.isPending}>
          Save changes
        </SubmitButton>
        {draft ? (
          <Button type="button" variant="outline" onClick={startOver}>
            Discard changes
          </Button>
        ) : null}
      </div>
    </form>
  )
}
