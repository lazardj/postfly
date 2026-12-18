"use client"

import { Undo2Icon } from "lucide-react"
import { useId } from "react"

import { Button } from "@workspace/ui/components/button"
import {
  Field,
  FieldDescription,
  FieldError,
  FieldGroup,
  FieldLabel,
} from "@workspace/ui/components/field"
import { Input } from "@workspace/ui/components/input"
import { Switch } from "@workspace/ui/components/switch"

import { HeaderFields } from "@/components/destinations/header-fields"
import { GuideLink } from "@/components/guide-link"
import { fieldOf, messageOf } from "@/lib/api/errors"
import type { components } from "@/lib/api/schema"
import {
  type DestinationField,
  type DestinationForm,
  MAX_CONCURRENCY,
  TIMEOUT_MS,
} from "@/lib/destinations/form"
import { SIGNING_GUIDE } from "@/lib/navigation"

type Destination = components["schemas"]["DestinationView"]

/** What the page says about the signing secret of a destination, which it cannot show. */
function secretNote(destination: Destination | undefined, unsigned: boolean) {
  if (!destination) {
    return (
      <>
        With a signing secret, Postfly signs every request in the{" "}
        <code className="font-mono text-xs">Postfly-Signature</code> header, so that the destination
        can check that it comes from Postfly. See{" "}
        <GuideLink href={SIGNING_GUIDE}>how to check a signature</GuideLink>.
      </>
    )
  }
  if (!destination.signingSecretSet) {
    return "Requests are not signed. Enter a secret to sign them."
  }
  if (unsigned) {
    return "Requests are not signed once the changes are saved."
  }
  const ends = destination.signingSecretHint
    ? ` The secret ends in ${destination.signingSecretHint}.`
    : ""
  return `Requests are signed.${ends} Enter another one to replace it.`
}

/**
 * The fields of a destination, for a new one and for one that there is.
 *
 * They have no rules of their own about what a value must be like. What the API says about a
 * request is shown at the field that it names.
 *
 * @param destination the destination that the form changes, or nothing for a new one
 * @param error what the API said about the last request, if it refused it
 * @param headersError what the form itself says about the headers: what the API cannot see
 */
export function DestinationFields({
  form,
  onChange,
  destination,
  error,
  headersError,
}: {
  form: DestinationForm
  onChange: (form: DestinationForm) => void
  destination?: Destination
  error?: unknown
  headersError?: string
}) {
  const id = useId()
  const refused = error ? fieldOf(error) : undefined
  const about = (field: DestinationField) => (refused === field ? messageOf(error) : undefined)
  const input = (field: DestinationField) => ({
    id: `${id}-${field}`,
    "aria-invalid": refused === field || undefined,
    // What a password manager and the browser would fill in is not what goes here.
    autoComplete: "off",
  })
  const set = (change: Partial<DestinationForm>) => onChange({ ...form, ...change })

  return (
    <FieldGroup>
      <Field data-invalid={refused === "name" || undefined}>
        <FieldLabel htmlFor={`${id}-name`}>Name</FieldLabel>
        <Input
          {...input("name")}
          value={form.name}
          onChange={(e) => set({ name: e.target.value })}
        />
        <FieldError>{about("name")}</FieldError>
      </Field>

      <Field data-invalid={refused === "url" || undefined}>
        <FieldLabel htmlFor={`${id}-url`}>URL</FieldLabel>
        <Input
          {...input("url")}
          className="font-mono"
          placeholder="https://billing.example.com/webhooks"
          value={form.url}
          onChange={(e) => set({ url: e.target.value })}
        />
        <FieldDescription>
          Where Postfly sends the events.
          {destination ? " The deliveries that are sent from now on go there." : ""}
        </FieldDescription>
        <FieldError>{about("url")}</FieldError>
      </Field>

      <HeaderFields
        form={form}
        onChange={onChange}
        unreadable={destination !== undefined && destination.headerNames === null}
        error={headersError ?? about("headers")}
      />

      <Field data-invalid={refused === "signingSecret" || undefined}>
        <FieldLabel htmlFor={`${id}-signingSecret`}>Signing secret</FieldLabel>
        <div className="flex flex-wrap items-center gap-2">
          <Input
            {...input("signingSecret")}
            type="password"
            className="min-w-0 flex-1 font-mono sm:max-w-md"
            // A secret that is taken away is not replaced at the same time.
            disabled={form.unsigned}
            value={form.signingSecret}
            onChange={(e) => set({ signingSecret: e.target.value })}
          />
          {destination?.signingSecretSet ? (
            form.unsigned ? (
              <Button type="button" variant="outline" onClick={() => set({ unsigned: false })}>
                <Undo2Icon aria-hidden="true" />
                Keep signing
              </Button>
            ) : (
              <Button
                type="button"
                variant="outline"
                onClick={() => set({ unsigned: true, signingSecret: "" })}
              >
                Stop signing
              </Button>
            )
          ) : null}
        </div>
        <FieldDescription>{secretNote(destination, form.unsigned)}</FieldDescription>
        <FieldError>{about("signingSecret")}</FieldError>
      </Field>

      <Field data-invalid={refused === "timeoutMs" || undefined}>
        <FieldLabel htmlFor={`${id}-timeoutMs`}>Timeout in milliseconds</FieldLabel>
        <Input
          {...input("timeoutMs")}
          inputMode="numeric"
          className="sm:w-64"
          placeholder={String(TIMEOUT_MS)}
          value={form.timeout}
          onChange={(e) => set({ timeout: e.target.value })}
        />
        <FieldDescription>
          How long Postfly waits for the answer to an attempt.
          {destination ? "" : ` ${TIMEOUT_MS} if this is empty.`}
        </FieldDescription>
        <FieldError>{about("timeoutMs")}</FieldError>
      </Field>

      <Field data-invalid={refused === "maxConcurrency" || undefined}>
        <FieldLabel htmlFor={`${id}-maxConcurrency`}>Deliveries at once</FieldLabel>
        <Input
          {...input("maxConcurrency")}
          inputMode="numeric"
          className="sm:w-64"
          placeholder={String(MAX_CONCURRENCY)}
          value={form.concurrency}
          onChange={(e) => set({ concurrency: e.target.value })}
        />
        <FieldDescription>
          How many deliveries may be under way to the destination at the same moment. The others
          wait for their turn.{destination ? "" : ` ${MAX_CONCURRENCY} if this is empty.`}
        </FieldDescription>
        <FieldError>{about("maxConcurrency")}</FieldError>
      </Field>

      {destination ? null : (
        <Field data-invalid={refused === "paused" || undefined}>
          <label className="flex w-fit items-center gap-2 text-sm font-medium">
            <Switch
              checked={form.paused}
              onCheckedChange={(paused) => set({ paused })}
              aria-invalid={refused === "paused" || undefined}
            />
            Start paused
          </label>
          <FieldDescription>
            A paused destination gets no deliveries: they wait until it is resumed. It gets a test
            request all the same, so that it can be tried first.
          </FieldDescription>
          <FieldError>{about("paused")}</FieldError>
        </Field>
      )}
    </FieldGroup>
  )
}
