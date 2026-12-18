"use client"

import { PlusIcon, XIcon } from "lucide-react"
import { useId } from "react"

import { Button } from "@workspace/ui/components/button"
import {
  Field,
  FieldDescription,
  FieldError,
  FieldLabel,
  FieldLegend,
  FieldSet,
} from "@workspace/ui/components/field"
import { Input } from "@workspace/ui/components/input"
import { Textarea } from "@workspace/ui/components/textarea"

import { type Choice, Choose } from "@/components/choose"
import { GuideLink } from "@/components/guide-link"
import { addRule, changeRule, type ConnectionForm, dropRule } from "@/lib/connections/form"
import {
  CONDITION_NAMES,
  CONDITIONS,
  hasTypedValue,
  kindsOf,
  type RuleFields,
  type RuleRow,
  TARGET_EXAMPLES,
  TARGET_NAMES,
  TARGETS,
  VALUE_KIND_NAMES,
} from "@/lib/connections/rules"
import { FILTERS_GUIDE } from "@/lib/navigation"

const TARGET_CHOICES: Choice[] = TARGETS.map((target) => ({
  label: TARGET_NAMES[target],
  value: target,
}))
const CONDITION_CHOICES: Choice[] = CONDITIONS.map((condition) => ({
  label: CONDITION_NAMES[condition],
  value: condition,
}))

/** The fields of one rule. */
function RuleRowFields({
  fields,
  onChange,
}: {
  fields: RuleFields
  onChange: (change: Partial<RuleFields>) => void
}) {
  const id = `${useId()}-rule`
  const kinds = kindsOf(fields.target, fields.condition)
  const typed = hasTypedValue(fields.condition, fields.kind)
  return (
    <>
      <div className="grid gap-3 sm:grid-cols-[10rem_1fr]">
        <Field>
          <FieldLabel htmlFor={`${id}-target`}>Look at</FieldLabel>
          <Choose
            id={`${id}-target`}
            choices={TARGET_CHOICES}
            value={fields.target}
            onChange={(target) => onChange({ target: target as RuleFields["target"] })}
            className="sm:w-full"
          />
        </Field>
        <Field>
          <FieldLabel htmlFor={`${id}-where`}>
            {fields.target === "path" ? "Path" : "Header name"}
          </FieldLabel>
          <Input
            id={`${id}-where`}
            className="font-mono"
            autoComplete="off"
            placeholder={TARGET_EXAMPLES[fields.target]}
            value={fields.where}
            onChange={(e) => onChange({ where: e.target.value })}
          />
        </Field>
      </div>
      <div className="flex flex-col gap-3 sm:flex-row sm:flex-wrap">
        <Field className="sm:w-44">
          <FieldLabel htmlFor={`${id}-condition`}>Condition</FieldLabel>
          <Choose
            id={`${id}-condition`}
            choices={CONDITION_CHOICES}
            value={fields.condition}
            onChange={(condition) => onChange({ condition: condition as RuleFields["condition"] })}
            className="sm:w-full"
          />
        </Field>
        {kinds.length > 1 ? (
          <Field className="sm:w-32">
            <FieldLabel htmlFor={`${id}-kind`}>Type</FieldLabel>
            <Choose
              id={`${id}-kind`}
              choices={kinds.map((kind) => ({ label: VALUE_KIND_NAMES[kind], value: kind }))}
              value={fields.kind}
              onChange={(kind) => onChange({ kind: kind as RuleFields["kind"] })}
              className="sm:w-full"
            />
          </Field>
        ) : null}
        {typed ? (
          <Field className="min-w-0 sm:min-w-48 sm:flex-1">
            {fields.condition === "in" ? (
              <>
                <FieldLabel htmlFor={`${id}-value`}>Values, one per line</FieldLabel>
                <Textarea
                  id={`${id}-value`}
                  // It grows with what is typed, and a long line would make the page wider than
                  // a phone.
                  className="font-mono contain-inline-size"
                  autoComplete="off"
                  value={fields.value}
                  onChange={(e) => onChange({ value: e.target.value })}
                />
              </>
            ) : (
              <>
                <FieldLabel htmlFor={`${id}-value`}>Value</FieldLabel>
                <Input
                  id={`${id}-value`}
                  className="font-mono"
                  autoComplete="off"
                  inputMode={fields.kind === "number" ? "decimal" : undefined}
                  value={fields.value}
                  onChange={(e) => onChange({ value: e.target.value })}
                />
              </>
            )}
          </Field>
        ) : null}
      </div>
    </>
  )
}

/** A rule that the fields cannot show, such as a list of values of more than one type. */
function KeptRule({ row }: { row: RuleRow }) {
  return (
    <div className="grid gap-2 text-sm">
      <p className="text-muted-foreground">
        The form cannot show this rule. It stays as it is, unless it is removed.
      </p>
      <pre className="overflow-x-auto rounded-md bg-muted px-3 py-2 font-mono text-xs contain-inline-size">
        {JSON.stringify(row.came)}
      </pre>
    </div>
  )
}

/**
 * The filter rules of a connection, a row for each. A rule is what was typed into its row, and
 * a rule that the rows cannot show is kept as it came.
 *
 * @param error what the API or the form said about the rules, if anything
 */
export function RuleFields({
  form,
  onChange,
  error,
}: {
  form: ConnectionForm
  onChange: (form: ConnectionForm) => void
  error?: string
}) {
  const headingId = useId()
  // A key that no row has: the rows that came from the API have keys below 0.
  const nextKey = Math.max(0, ...form.rules.map((row) => row.key)) + 1

  return (
    <FieldSet data-invalid={error === undefined ? undefined : true}>
      <FieldLegend>Filter rules</FieldLegend>
      <FieldDescription>
        An event goes to the destination when it matches every rule. Without rules, every event of
        the source goes. See <GuideLink href={FILTERS_GUIDE}>how a rule compares</GuideLink>.
      </FieldDescription>
      {form.rules.length === 0 ? (
        <p className="text-sm text-muted-foreground">No rules: every event goes.</p>
      ) : (
        <div className="grid gap-3">
          {form.rules.map((row, index) => (
            <div
              key={row.key}
              role="group"
              aria-labelledby={`${headingId}-${row.key}`}
              className="grid gap-3 rounded-lg border p-3"
            >
              <div className="flex items-center justify-between gap-2">
                <span id={`${headingId}-${row.key}`} className="text-sm font-medium">
                  Rule {index + 1}
                </span>
                <Button
                  type="button"
                  variant="ghost"
                  size="sm"
                  aria-label={`Remove rule ${index + 1}`}
                  onClick={() => onChange(dropRule(form, row.key))}
                >
                  <XIcon aria-hidden="true" />
                  Remove
                </Button>
              </div>
              {row.fields ? (
                <RuleRowFields
                  fields={row.fields}
                  onChange={(change) => onChange(changeRule(form, row.key, change))}
                />
              ) : (
                <KeptRule row={row} />
              )}
            </div>
          ))}
        </div>
      )}
      <div>
        <Button type="button" variant="outline" onClick={() => onChange(addRule(form, nextKey))}>
          <PlusIcon aria-hidden="true" />
          Add rule
        </Button>
      </div>
      <FieldError>{error}</FieldError>
    </FieldSet>
  )
}
