"use client"

import Link from "next/link"
import { useId } from "react"

import {
  Field,
  FieldDescription,
  FieldError,
  FieldGroup,
  FieldLabel,
} from "@workspace/ui/components/field"
import { Input } from "@workspace/ui/components/input"
import { Skeleton } from "@workspace/ui/components/skeleton"
import { Switch } from "@workspace/ui/components/switch"

import { type Choice, Choose } from "@/components/choose"
import { RetryFields } from "@/components/connections/retry-fields"
import { RuleFields } from "@/components/connections/rule-fields"
import { TEXT_LINK } from "@/components/guide-link"
import { fieldOf, messageOf } from "@/lib/api/errors"
import { $api } from "@/lib/api/query"
import type { ConnectionField, ConnectionForm } from "@/lib/connections/form"
import { shortId } from "@/lib/format"
import { NEW_DESTINATION_PATH, NEW_SOURCE_PATH } from "@/lib/navigation"

/**
 * The things to choose an end of a connection from, by their names. One that the form starts
 * with and the API does not list, such as one from the address of the page, is there by its
 * short id, for the API to say what it thinks of it.
 */
function choicesOf(items: { id: string; name: string }[] | undefined, chosen: string): Choice[] {
  const choices = (items ?? []).map((item) => ({ label: item.name, value: item.id }))
  return chosen === "" || choices.some((choice) => choice.value === chosen)
    ? choices
    : [...choices, { label: shortId(chosen), value: chosen }]
}

/**
 * A gray bar in the place of a list to choose from, until the API has said what is in it. An
 * end that the form starts with would be its short id until then, and the list would be empty.
 * The field that shows it asks the question, so that the bar goes when the API did not answer
 * too: a field that appeared then would ask again, and bring the bar back.
 */
function ChoicesSkeleton({ what }: { what: string }) {
  return (
    <div role="status" aria-label={`Loading the ${what}`}>
      <Skeleton className="h-8 w-full sm:w-64" />
    </div>
  )
}

/** The source and the destination of a new connection, to choose from those that there are. */
function EndFields({
  form,
  onChange,
  about,
}: {
  form: ConnectionForm
  onChange: (form: ConnectionForm) => void
  about: (field: ConnectionField) => string | undefined
}) {
  const id = useId()
  const sources = $api.useQuery("get", "/api/sources")
  const destinations = $api.useQuery("get", "/api/destinations")
  const sourceError = about("sourceId")
  const destinationError = about("destinationId")

  return (
    <>
      <Field data-invalid={sourceError === undefined ? undefined : true}>
        <FieldLabel htmlFor={`${id}-source`}>Source</FieldLabel>
        {sources.isPending ? (
          <ChoicesSkeleton what="sources" />
        ) : (
          <Choose
            id={`${id}-source`}
            choices={choicesOf(sources.data?.items, form.sourceId)}
            value={form.sourceId}
            onChange={(sourceId) => onChange({ ...form, sourceId })}
            invalid={sourceError !== undefined}
            placeholder="Choose a source"
          />
        )}
        <FieldDescription>
          {sources.data?.items.length === 0 ? (
            <>
              There is no source yet.{" "}
              <Link href={NEW_SOURCE_PATH} className={TEXT_LINK}>
                Create one
              </Link>{" "}
              first.
            </>
          ) : (
            "Whose events the connection passes on. A connection keeps its source."
          )}
        </FieldDescription>
        <FieldError>{sources.isError ? messageOf(sources.error) : undefined}</FieldError>
        <FieldError>{sourceError}</FieldError>
      </Field>

      <Field data-invalid={destinationError === undefined ? undefined : true}>
        <FieldLabel htmlFor={`${id}-destination`}>Destination</FieldLabel>
        {destinations.isPending ? (
          <ChoicesSkeleton what="destinations" />
        ) : (
          <Choose
            id={`${id}-destination`}
            choices={choicesOf(destinations.data?.items, form.destinationId)}
            value={form.destinationId}
            onChange={(destinationId) => onChange({ ...form, destinationId })}
            invalid={destinationError !== undefined}
            placeholder="Choose a destination"
          />
        )}
        <FieldDescription>
          {destinations.data?.items.length === 0 ? (
            <>
              There is no destination yet.{" "}
              <Link href={NEW_DESTINATION_PATH} className={TEXT_LINK}>
                Create one
              </Link>{" "}
              first.
            </>
          ) : (
            "Where the events go. A connection keeps its destination."
          )}
        </FieldDescription>
        <FieldError>{destinations.isError ? messageOf(destinations.error) : undefined}</FieldError>
        <FieldError>{destinationError}</FieldError>
      </Field>
    </>
  )
}

/**
 * The fields of a connection, for a new one and for one that there is. Only a new one has its
 * source and its destination to choose: a connection keeps them.
 *
 * They have no rules of their own about what a value must be like, but for what the API cannot
 * see. What the API says about a request is shown at the field that it names.
 *
 * @param isNew whether the form creates the connection
 * @param error what the API said about the last request, if it refused it
 * @param rulesError what the form itself says about the rules: what the API cannot see
 */
export function ConnectionFields({
  form,
  onChange,
  isNew,
  error,
  rulesError,
}: {
  form: ConnectionForm
  onChange: (form: ConnectionForm) => void
  isNew: boolean
  error?: unknown
  rulesError?: string
}) {
  const id = useId()
  const refused = error ? fieldOf(error) : undefined
  const about = (field: ConnectionField) => (refused === field ? messageOf(error) : undefined)

  return (
    <FieldGroup>
      {isNew ? <EndFields form={form} onChange={onChange} about={about} /> : null}

      <Field data-invalid={refused === "name" || undefined}>
        <FieldLabel htmlFor={`${id}-name`}>Name</FieldLabel>
        <Input
          id={`${id}-name`}
          autoComplete="off"
          aria-invalid={refused === "name" || undefined}
          value={form.name}
          onChange={(e) => onChange({ ...form, name: e.target.value })}
        />
        <FieldDescription>
          Optional. Without a name, the connection is called by its source and its destination.
        </FieldDescription>
        <FieldError>{about("name")}</FieldError>
      </Field>

      <RuleFields form={form} onChange={onChange} error={rulesError ?? about("filterRules")} />

      <RetryFields form={form} onChange={onChange} error={about("retryPolicy")} />

      <Field data-invalid={refused === "enabled" || undefined}>
        <label className="flex w-fit items-center gap-2 text-sm font-medium">
          <Switch
            checked={form.enabled}
            onCheckedChange={(enabled) => onChange({ ...form, enabled })}
            aria-invalid={refused === "enabled" || undefined}
          />
          Enabled
        </label>
        <FieldDescription>
          A connection that is not enabled passes no events on. This switch and the rules count for
          the events that arrive from then on, and not for those before.
        </FieldDescription>
        <FieldError>{about("enabled")}</FieldError>
      </Field>
    </FieldGroup>
  )
}
