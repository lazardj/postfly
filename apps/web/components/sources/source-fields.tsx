"use client"

import { useId } from "react"

import {
  Field,
  FieldDescription,
  FieldError,
  FieldGroup,
  FieldLabel,
  FieldLegend,
  FieldSet,
} from "@workspace/ui/components/field"
import { Input } from "@workspace/ui/components/input"
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
} from "@workspace/ui/components/select"
import { Switch } from "@workspace/ui/components/switch"

import { VerifierNotes } from "@/components/sources/verifier-notes"
import { fieldOf, messageOf } from "@/lib/api/errors"
import type { components } from "@/lib/api/schema"
import type { SourceField, SourceForm } from "@/lib/sources/form"
import {
  ALGORITHM_NAMES,
  checksSignature,
  DEDUPE_MODES,
  DEDUPE_NOTES,
  type DedupeMode,
  ENCODING_NAMES,
  HMAC_ALGORITHMS,
  HMAC_ENCODINGS,
  isVerifier,
  STRIPE_TOLERANCE,
  verifierName,
  VERIFIERS,
} from "@/lib/sources/verifiers"

type Source = components["schemas"]["SourceView"]

interface Choice {
  label: string
  value: string
}

const DEDUPE_CHOICES: Choice[] = DEDUPE_MODES.map((mode) => ({
  label: DEDUPE_NOTES[mode].name,
  value: mode,
}))
const ALGORITHM_CHOICES: Choice[] = HMAC_ALGORITHMS.map((algorithm) => ({
  label: ALGORITHM_NAMES[algorithm],
  value: algorithm,
}))
const ENCODING_CHOICES: Choice[] = HMAC_ENCODINGS.map((encoding) => ({
  label: ENCODING_NAMES[encoding],
  value: encoding,
}))

/** One of a few things to choose, with a label of its own. */
function Choose({
  id,
  choices,
  value,
  onChange,
  invalid,
}: {
  id: string
  choices: Choice[]
  value: string
  onChange: (value: string) => void
  invalid?: boolean
}) {
  return (
    <Select
      items={choices}
      value={value}
      onValueChange={(next) => {
        if (typeof next === "string") {
          onChange(next)
        }
      }}
    >
      <SelectTrigger id={id} aria-invalid={invalid || undefined} className="w-full sm:w-64">
        <SelectValue />
      </SelectTrigger>
      <SelectContent>
        {choices.map((choice) => (
          <SelectItem key={choice.value} value={choice.value}>
            {choice.label}
          </SelectItem>
        ))}
      </SelectContent>
    </Select>
  )
}

/** What the page says about the secret of a source, which it cannot show. */
function secretNote(source: Source | undefined): string {
  if (!source) {
    return (
      "The secret that the sender signs its webhooks with. Without one the source refuses" +
      " every webhook. Enter it here, or let Postfly make one once the source is there."
    )
  }
  if (!source.secretSet) {
    return (
      "The source has no secret, so it refuses every webhook. Enter the one that the sender" +
      " signs with, or let Postfly make one."
    )
  }
  const ends = source.secretHint ? ` It ends in ${source.secretHint}.` : ""
  return `The source has a secret.${ends} Enter another one to replace it.`
}

/**
 * The fields of a source, for a new one and for one that there is.
 *
 * They have no rules of their own about what a value must be like. What the API says about a
 * request is shown at the field that it names.
 *
 * @param source the source that the form changes, or nothing for a new one
 * @param error what the API said about the last request, if it refused it
 * @param secretAction what stands next to the field of the secret, such as a button that
 *     lets Postfly make one
 */
export function SourceFields({
  form,
  onChange,
  source,
  error,
  secretAction,
}: {
  form: SourceForm
  onChange: (change: Partial<SourceForm>) => void
  source?: Source
  error?: unknown
  secretAction?: React.ReactNode
}) {
  const id = useId()
  const refused = error ? fieldOf(error) : undefined
  const about = (field: SourceField) => (refused === field ? messageOf(error) : undefined)
  const input = (field: SourceField) => ({
    id: `${id}-${field}`,
    "aria-invalid": refused === field || undefined,
    // What a password manager and the browser would fill in is not what goes here.
    autoComplete: "off",
  })
  // A verifier that the app does not know stays what it is, until another one is chosen.
  const verifiers: Choice[] = [
    ...VERIFIERS.map((verifier) => ({ label: verifierName(verifier), value: verifier })),
    ...(isVerifier(form.verifier) ? [] : [{ label: form.verifier, value: form.verifier }]),
  ]

  return (
    <FieldGroup>
      <Field data-invalid={refused === "name" || undefined}>
        <FieldLabel htmlFor={`${id}-name`}>Name</FieldLabel>
        <Input
          {...input("name")}
          value={form.name}
          onChange={(event) => onChange({ name: event.target.value })}
        />
        <FieldError>{about("name")}</FieldError>
      </Field>

      <Field data-invalid={refused === "slug" || undefined}>
        <FieldLabel htmlFor={`${id}-slug`}>Slug</FieldLabel>
        <Input
          {...input("slug")}
          className="font-mono"
          placeholder={source ? undefined : "A random one"}
          value={form.slug}
          onChange={(event) => onChange({ slug: event.target.value })}
        />
        <FieldDescription>
          {source
            ? "The end of the URL of the source. With another slug the source has another" +
              " URL, and the old one stops working."
            : "The end of the URL of the source. Leave it empty, and Postfly makes one that" +
              " cannot be guessed."}
        </FieldDescription>
        <FieldError>{about("slug")}</FieldError>
      </Field>

      <Field data-invalid={refused === "verifier" || undefined}>
        <FieldLabel htmlFor={`${id}-verifier`}>Verifier</FieldLabel>
        <Choose
          id={`${id}-verifier`}
          choices={verifiers}
          value={form.verifier}
          onChange={(verifier) => onChange({ verifier })}
          invalid={refused === "verifier"}
        />
        <FieldDescription>
          <VerifierNotes verifier={form.verifier} />
        </FieldDescription>
        <FieldError>{about("verifier")}</FieldError>
      </Field>

      {form.verifier === "stripe" ? (
        <Field data-invalid={refused === "verifierConfig" || undefined}>
          <FieldLabel htmlFor={`${id}-verifierConfig`}>Tolerance in seconds</FieldLabel>
          <Input
            {...input("verifierConfig")}
            inputMode="numeric"
            className="sm:w-64"
            placeholder={String(STRIPE_TOLERANCE)}
            value={form.tolerance}
            onChange={(event) => onChange({ tolerance: event.target.value })}
          />
          <FieldDescription>
            How far the timestamp of a webhook may be from the current time. {STRIPE_TOLERANCE}{" "}
            seconds if this is empty.
          </FieldDescription>
          <FieldError>{about("verifierConfig")}</FieldError>
        </Field>
      ) : null}

      {form.verifier === "hmac" ? (
        <FieldSet data-invalid={refused === "verifierConfig" || undefined}>
          <FieldLegend variant="label">The signature</FieldLegend>
          <FieldGroup className="gap-4">
            <Field>
              <FieldLabel htmlFor={`${id}-verifierConfig`}>Header</FieldLabel>
              <Input
                {...input("verifierConfig")}
                className="font-mono sm:w-64"
                placeholder="X-Signature"
                value={form.hmacHeader}
                onChange={(event) => onChange({ hmacHeader: event.target.value })}
              />
              <FieldDescription>The header that has the signature.</FieldDescription>
            </Field>
            <Field>
              <FieldLabel htmlFor={`${id}-algorithm`}>Hash</FieldLabel>
              <Choose
                id={`${id}-algorithm`}
                choices={ALGORITHM_CHOICES}
                value={form.hmacAlgorithm}
                onChange={(hmacAlgorithm) => onChange({ hmacAlgorithm })}
              />
            </Field>
            <Field>
              <FieldLabel htmlFor={`${id}-encoding`}>Encoding</FieldLabel>
              <Choose
                id={`${id}-encoding`}
                choices={ENCODING_CHOICES}
                value={form.hmacEncoding}
                onChange={(hmacEncoding) => onChange({ hmacEncoding })}
              />
            </Field>
            <Field>
              <FieldLabel htmlFor={`${id}-prefix`}>Prefix</FieldLabel>
              <Input
                id={`${id}-prefix`}
                autoComplete="off"
                className="font-mono sm:w-64"
                placeholder="sha256="
                value={form.hmacPrefix}
                onChange={(event) => onChange({ hmacPrefix: event.target.value })}
              />
              <FieldDescription>
                What the header has before the signature, if anything.
              </FieldDescription>
            </Field>
            <FieldError>{about("verifierConfig")}</FieldError>
          </FieldGroup>
        </FieldSet>
      ) : null}

      {checksSignature(form.verifier) ? (
        <Field data-invalid={refused === "secret" || undefined}>
          <FieldLabel htmlFor={`${id}-secret`}>Secret</FieldLabel>
          <div className="flex flex-wrap items-center gap-2">
            <Input
              {...input("secret")}
              type="password"
              className="min-w-0 flex-1 font-mono sm:max-w-md"
              value={form.secret}
              onChange={(event) => onChange({ secret: event.target.value })}
            />
            {secretAction}
          </div>
          <FieldDescription>{secretNote(source)}</FieldDescription>
          <FieldError>{about("secret")}</FieldError>
        </Field>
      ) : null}

      <Field data-invalid={refused === "dedupeMode" || undefined}>
        <FieldLabel htmlFor={`${id}-dedupeMode`}>Recognize a webhook that is sent twice</FieldLabel>
        <Choose
          id={`${id}-dedupeMode`}
          choices={DEDUPE_CHOICES}
          value={form.dedupeMode}
          onChange={(mode) => onChange({ dedupeMode: mode as DedupeMode })}
          invalid={refused === "dedupeMode"}
        />
        <FieldDescription>{DEDUPE_NOTES[form.dedupeMode].means}</FieldDescription>
        <FieldError>{about("dedupeMode")}</FieldError>
      </Field>

      {form.dedupeMode === "header" ? (
        <Field data-invalid={refused === "dedupeHeader" || undefined}>
          <FieldLabel htmlFor={`${id}-dedupeHeader`}>Dedupe header</FieldLabel>
          <Input
            {...input("dedupeHeader")}
            className="font-mono sm:w-64"
            placeholder="X-Request-Id"
            value={form.dedupeHeader}
            onChange={(event) => onChange({ dedupeHeader: event.target.value })}
          />
          <FieldError>{about("dedupeHeader")}</FieldError>
        </Field>
      ) : null}

      <Field data-invalid={refused === "enabled" || undefined}>
        <label className="flex w-fit items-center gap-2 text-sm font-medium">
          <Switch
            checked={form.enabled}
            onCheckedChange={(enabled) => onChange({ enabled })}
            aria-invalid={refused === "enabled" || undefined}
          />
          Enabled
        </label>
        <FieldDescription>
          A source that is not enabled answers its webhooks with 404 and stores nothing.
        </FieldDescription>
        <FieldError>{about("enabled")}</FieldError>
      </Field>
    </FieldGroup>
  )
}
