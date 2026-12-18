"use client"

import { useQueryClient } from "@tanstack/react-query"
import { useState } from "react"
import { toast } from "sonner"

import { Button } from "@workspace/ui/components/button"
import { FieldError } from "@workspace/ui/components/field"

import { ConnectionFields } from "@/components/connections/connection-fields"
import { SubmitButton } from "@/components/submit-button"
import { fieldOf, messageOf } from "@/lib/api/errors"
import { $api } from "@/lib/api/query"
import type { components } from "@/lib/api/schema"
import {
  changesNothing,
  connectionChange,
  type ConnectionForm,
  formOf,
  hasPlace,
} from "@/lib/connections/form"
import { rulesProblem } from "@/lib/connections/rules"

type Connection = components["schemas"]["ConnectionView"]

/** What was typed into the form, and the connection as it was when the typing began. */
interface Draft {
  before: Connection
  form: ConnectionForm
}

/**
 * The settings of a connection as a form. It shows the connection as it is until something is
 * typed, and sends the fields that were changed and no others (`connectionChange`).
 *
 * @param startOver puts a new form in the place of this one, when it is saved and when what was
 *     typed is taken back
 */
export function EditConnection({
  connection,
  startOver,
}: {
  connection: Connection
  startOver: () => void
}) {
  const client = useQueryClient()
  const [draft, setDraft] = useState<Draft | null>(null)
  // What the form said about the rules, when it was last sent: the API cannot see that.
  const [problem, setProblem] = useState<string>()
  const before = draft?.before ?? connection
  const form = draft?.form ?? formOf(connection)
  const change = connectionChange(form, before)
  const save = $api.useMutation("patch", "/api/connections/{id}", {
    onSuccess: (saved) => {
      const one = $api.queryOptions("get", "/api/connections/{id}", {
        params: { path: { id: saved.id } },
      })
      client.setQueryData(one.queryKey, saved)
      void client.invalidateQueries({ queryKey: ["get", "/api/connections"] })
      toast.success("The changes are saved.")
      // The new form shows the connection as the API has it now.
      startOver()
    },
  })
  const error = problem === undefined ? save.error : undefined

  return (
    <form
      className="grid max-w-2xl gap-6"
      onSubmit={(event) => {
        event.preventDefault()
        const found = rulesProblem(form.rules)
        setProblem(found)
        if (found === undefined) {
          save.mutate({ params: { path: { id: connection.id } }, body: change })
        }
      }}
    >
      <ConnectionFields
        form={form}
        onChange={(typed) => setDraft({ before, form: typed })}
        isNew={false}
        error={error}
        rulesError={problem}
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
