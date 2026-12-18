"use client"

import { useQueryClient } from "@tanstack/react-query"
import { useState } from "react"
import { toast } from "sonner"

import { Button } from "@workspace/ui/components/button"
import { FieldError } from "@workspace/ui/components/field"

import { DestinationFields } from "@/components/destinations/destination-fields"
import { SubmitButton } from "@/components/submit-button"
import { fieldOf, messageOf } from "@/lib/api/errors"
import { $api } from "@/lib/api/query"
import type { components } from "@/lib/api/schema"
import {
  changesNothing,
  type DestinationForm,
  destinationChange,
  formOf,
  hasPlace,
  namedTwice,
  twiceMessage,
} from "@/lib/destinations/form"

type Destination = components["schemas"]["DestinationView"]

/** What was typed into the form, and the destination as it was when the typing began. */
interface Draft {
  before: Destination
  form: DestinationForm
}

/**
 * The settings of a destination as a form. It shows the destination as it is until something
 * is typed, and sends the fields that were changed and no others (`destinationChange`).
 *
 * @param startOver puts a new form in the place of this one, when it is saved and when what was
 *     typed is taken back: nothing of what was typed, such as a secret, stays in the memory of
 *     the page then
 */
export function EditDestination({
  destination,
  startOver,
}: {
  destination: Destination
  startOver: () => void
}) {
  const client = useQueryClient()
  const [draft, setDraft] = useState<Draft | null>(null)
  // A name that the form gives two headers, when it was last sent: the API cannot see that.
  const [twice, setTwice] = useState<string>()
  const before = draft?.before ?? destination
  const form = draft?.form ?? formOf(destination)
  const change = destinationChange(form, before)
  const save = $api.useMutation("patch", "/api/destinations/{id}", {
    // Not kept when the form is gone: the request can have secrets.
    gcTime: 0,
    onSuccess: (saved) => {
      const one = $api.queryOptions("get", "/api/destinations/{id}", {
        params: { path: { id: saved.id } },
      })
      client.setQueryData(one.queryKey, saved)
      void client.invalidateQueries({ queryKey: ["get", "/api/destinations"] })
      toast.success("The changes are saved.")
      // The new form shows the destination as the API has it now, and no secret.
      startOver()
    },
  })
  const error = twice === undefined ? save.error : undefined

  return (
    <form
      className="grid max-w-2xl gap-6"
      onSubmit={(event) => {
        event.preventDefault()
        const name = namedTwice(form)
        setTwice(name)
        if (name === undefined) {
          save.mutate({ params: { path: { id: destination.id } }, body: change })
        }
      }}
    >
      <DestinationFields
        form={form}
        destination={destination}
        onChange={(typed) => setDraft({ before, form: typed })}
        error={error}
        headersError={twice === undefined ? undefined : twiceMessage(twice)}
      />
      {error && !hasPlace(fieldOf(error), false) ? (
        <FieldError>{messageOf(error)}</FieldError>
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
