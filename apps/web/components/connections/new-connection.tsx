"use client"

import { useQueryClient } from "@tanstack/react-query"
import { useRouter, useSearchParams } from "next/navigation"
import { useState } from "react"
import { toast } from "sonner"

import { FieldError } from "@workspace/ui/components/field"

import { ConnectionFields } from "@/components/connections/connection-fields"
import { LinkButton } from "@/components/link-button"
import { SubmitButton } from "@/components/submit-button"
import { fieldOf, messageOf } from "@/lib/api/errors"
import { $api } from "@/lib/api/query"
import { hasPlace, newConnection, newConnectionForm } from "@/lib/connections/form"
import { rulesProblem } from "@/lib/connections/rules"
import { connectionPath, connectionsPath } from "@/lib/navigation"

/**
 * The form that creates a connection. It starts with the source and the destination that the
 * address names (`?source=`, `?destination=`), such as those of the page that led to it. What it
 * sends is what was typed, and what the API says about it is shown. The connection that it made
 * is then on a page of its own.
 */
export function NewConnection() {
  const params = useSearchParams()
  const router = useRouter()
  const client = useQueryClient()
  const [form, setForm] = useState(() =>
    newConnectionForm(params.get("source") ?? "", params.get("destination") ?? "")
  )
  // What the form said about the rules, when it was last sent: the API cannot see that.
  const [problem, setProblem] = useState<string>()
  const create = $api.useMutation("post", "/api/connections", {
    onSuccess: (connection) => {
      void client.invalidateQueries({ queryKey: ["get", "/api/connections"] })
      toast.success("The connection is created.")
      router.push(connectionPath(connection.id))
    },
  })
  // What the API said is about a request before the one that the form held back.
  const error = problem === undefined ? create.error : undefined

  return (
    <form
      className="grid max-w-2xl gap-6"
      onSubmit={(event) => {
        event.preventDefault()
        const found = rulesProblem(form.rules)
        setProblem(found)
        if (found === undefined) {
          create.mutate({ body: newConnection(form) })
        }
      }}
    >
      <ConnectionFields form={form} onChange={setForm} isNew error={error} rulesError={problem} />
      {/* What the API says about something that no field on the screen stands for. */}
      {error && !hasPlace(fieldOf(error), true) ? (
        <FieldError>{messageOf(error)}</FieldError>
      ) : null}
      <div className="flex flex-wrap gap-2">
        {/* Until the page of the new connection is there, and not only until the answer is. */}
        <SubmitButton busy={create.isPending || create.isSuccess}>Create connection</SubmitButton>
        <LinkButton href={connectionsPath()} size="default">
          Cancel
        </LinkButton>
      </div>
    </form>
  )
}
