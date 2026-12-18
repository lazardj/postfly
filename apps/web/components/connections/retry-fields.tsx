"use client"

import { useId } from "react"

import {
  Field,
  FieldDescription,
  FieldError,
  FieldLabel,
  FieldLegend,
  FieldSet,
} from "@workspace/ui/components/field"
import { Input } from "@workspace/ui/components/input"
import { Switch } from "@workspace/ui/components/switch"

import { GuideLink } from "@/components/guide-link"
import { type ConnectionForm, DEFAULT_RETRY_POLICY, scheduleText } from "@/lib/connections/form"
import { RETRY_POLICY_GUIDE } from "@/lib/navigation"

/** A unit of a wait, as it is written. */
const Unit = ({ children }: { children: string }) => (
  <code className="font-mono text-xs">{children}</code>
)

/**
 * The retry policy of a connection. A field that is empty gets what Postfly gives it, which the
 * field shows while it is empty.
 *
 * @param error what the API said about the retry policy, if it refused it
 */
export function RetryFields({
  form,
  onChange,
  error,
}: {
  form: ConnectionForm
  onChange: (form: ConnectionForm) => void
  error?: string
}) {
  const id = useId()
  const invalid = error === undefined ? undefined : true
  const set = (change: Partial<ConnectionForm>) => onChange({ ...form, ...change })

  return (
    <FieldSet data-invalid={invalid}>
      <FieldLegend>Retries</FieldLegend>
      <FieldDescription>
        How often and when a delivery that failed is tried again. A change counts for the deliveries
        that are under way too. An empty field gets Postfly&apos;s default. See{" "}
        <GuideLink href={RETRY_POLICY_GUIDE}>the retry policy</GuideLink>.
      </FieldDescription>
      <Field>
        <FieldLabel htmlFor={`${id}-maxAttempts`}>Attempts at most</FieldLabel>
        <Input
          id={`${id}-maxAttempts`}
          inputMode="numeric"
          autoComplete="off"
          className="sm:w-64"
          aria-invalid={invalid}
          placeholder={String(DEFAULT_RETRY_POLICY.maxAttempts)}
          value={form.maxAttempts}
          onChange={(e) => set({ maxAttempts: e.target.value })}
        />
        <FieldDescription>The first try included, from 1 to 100.</FieldDescription>
      </Field>
      <Field>
        <FieldLabel htmlFor={`${id}-schedule`}>Waits</FieldLabel>
        <Input
          id={`${id}-schedule`}
          autoComplete="off"
          className="font-mono"
          aria-invalid={invalid}
          placeholder={scheduleText(DEFAULT_RETRY_POLICY.schedule)}
          value={form.schedule}
          onChange={(e) => set({ schedule: e.target.value })}
        />
        <FieldDescription>
          The wait before the second try, before the third, and so on, apart by commas. A wait is a
          whole number and <Unit>s</Unit>, <Unit>m</Unit>, <Unit>h</Unit> or <Unit>d</Unit>. With
          more tries than waits, the last wait counts again.
        </FieldDescription>
      </Field>
      <Field>
        <FieldLabel htmlFor={`${id}-jitter`}>Jitter</FieldLabel>
        <Input
          id={`${id}-jitter`}
          inputMode="decimal"
          autoComplete="off"
          className="sm:w-64"
          aria-invalid={invalid}
          placeholder={String(DEFAULT_RETRY_POLICY.jitter)}
          value={form.jitter}
          onChange={(e) => set({ jitter: e.target.value })}
        />
        <FieldDescription>
          How far a wait may be off, as a part of it, from 0 to 1. With 0.2, a wait of 10 seconds
          becomes anything from 8 to 12.
        </FieldDescription>
      </Field>
      <Field>
        <label className="flex w-fit items-center gap-2 text-sm font-medium">
          <Switch
            checked={form.retryOn4xx}
            onCheckedChange={(retryOn4xx) => set({ retryOn4xx })}
            aria-invalid={invalid}
          />
          Retry 4xx answers
        </label>
        <FieldDescription>
          A delivery fails on a 4xx status, but for 408 and 429. Turn this on for a destination that
          answers 4xx for what passes, such as 404 while it is deployed.
        </FieldDescription>
      </Field>
      <FieldError>{error}</FieldError>
    </FieldSet>
  )
}
