"use client"

import { cn } from "@workspace/ui/lib/utils"
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
} from "@workspace/ui/components/select"

/** One of the things to choose from, and what the list calls it. */
export interface Choice {
  label: string
  value: string
}

/**
 * One of a few things to choose, with a label of its own: a `FieldLabel` whose `htmlFor` is
 * the `id`.
 *
 * @param placeholder what the button says while nothing is chosen
 */
export function Choose({
  id,
  choices,
  value,
  onChange,
  invalid,
  placeholder,
  className,
}: {
  id: string
  choices: Choice[]
  value: string
  onChange: (value: string) => void
  invalid?: boolean
  placeholder?: string
  className?: string
}) {
  return (
    <Select
      items={choices}
      // A value that is none of the choices, such as nothing, shows the placeholder.
      value={value}
      onValueChange={(next) => {
        if (typeof next === "string") {
          onChange(next)
        }
      }}
    >
      <SelectTrigger
        id={id}
        aria-invalid={invalid || undefined}
        className={cn("w-full sm:w-64", className)}
      >
        <SelectValue placeholder={placeholder} />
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
