"use client"

import { useQueryClient } from "@tanstack/react-query"
import { useRouter } from "next/navigation"
import { useState } from "react"
import { toast } from "sonner"

import { FieldError } from "@workspace/ui/components/field"

import { DestinationFields } from "@/components/destinations/destination-fields"
import { LinkButton } from "@/components/link-button"
import { SubmitButton } from "@/components/submit-button"
import { fieldOf, messageOf } from "@/lib/api/errors"
import { $api } from "@/lib/api/query"
import {
  hasPlace,
  NEW_DESTINATION,
  namedTwice,
  newDestination,
  twiceMessage,
} from "@/lib/destinations/form"
import { destinationPath } from "@/lib/navigation"

/**
 * The form that creates a destination. What it sends is what was typed, and what the API says
 * about it is shown. The destination that it made is then on a page of its own.
 */
export function NewDestination() {
  const router = useRouter()
  const client = useQueryClient()
  const [form, setForm] = useState(NEW_DESTINATION)
  // A name that the form gives two headers, when it was last sent: the API cannot see that.
  const [twice, setTwice] = useState<string>()
  const create = $api.useMutation("post", "/api/destinations", {
    // Not kept when the form is gone: the request can have secrets.
    gcTime: 0,
    onSuccess: (destination) => {
      void client.invalidateQueries({ queryKey: ["get", "/api/destinations"] })
      toast.success(`${destination.name} is created.`)
      router.push(destinationPath(destination.id))
    },
  })
  // What the API said is about a request before the one that the form held back.
  const error = twice === undefined ? create.error : undefined

  return (
    <form
      className="grid max-w-2xl gap-6"
      onSubmit={(event) => {
        event.preventDefault()
        const name = namedTwice(form)
        setTwice(name)
        if (name === undefined) {
          create.mutate({ body: newDestination(form) })
        }
      }}
    >
      <DestinationFields
        form={form}
        onChange={setForm}
        error={error}
        headersError={twice === undefined ? undefined : twiceMessage(twice)}
      />
      {/* What the API says about something that no field on the screen stands for. */}
      {error && !hasPlace(fieldOf(error), true) ? (
        <FieldError>{messageOf(error)}</FieldError>
      ) : null}
      <div className="flex flex-wrap gap-2">
        {/* Until the page of the new destination is there, and not only until the answer is. */}
        <SubmitButton busy={create.isPending || create.isSuccess}>Create destination</SubmitButton>
        <LinkButton href="/destinations" size="default">
          Cancel
        </LinkButton>
      </div>
    </form>
  )
}
