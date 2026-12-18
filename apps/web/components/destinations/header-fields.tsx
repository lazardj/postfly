"use client"

import { PlusIcon, Undo2Icon, XIcon } from "lucide-react"
import { useRef } from "react"

import { Button } from "@workspace/ui/components/button"
import { FieldDescription, FieldError, FieldLegend, FieldSet } from "@workspace/ui/components/field"
import { Input } from "@workspace/ui/components/input"

import { GuideLink } from "@/components/guide-link"
import {
  addHeader,
  changeAdded,
  changeKnown,
  type DestinationForm,
  dropAdded,
} from "@/lib/destinations/form"
import { HEADERS_GUIDE } from "@/lib/navigation"

/** What a field of a header says, for whoever does not see the row that it stands in. */
const numbered = (index: number) => `header ${index + 1}`

/**
 * The headers of a destination, which every request to it gets. Their values are secrets: no
 * answer of the API has them. So a header that the destination has is shown by its name, and
 * gets a new value or is taken away, each by itself.
 *
 * @param unreadable whether the API cannot read the headers that the destination has: the one
 *     thing to do then is to take them all away
 * @param error what is wrong with the headers, as the API or the form says it
 */
export function HeaderFields({
  form,
  onChange,
  unreadable = false,
  error,
}: {
  form: DestinationForm
  onChange: (form: DestinationForm) => void
  unreadable?: boolean
  error?: string
}) {
  // The rows that the form adds need keys that stay with them while others go.
  const next = useRef(0)
  const add = () => {
    next.current += 1
    onChange(addHeader(form, next.current))
  }

  return (
    <FieldSet data-invalid={error ? true : undefined}>
      <FieldLegend variant="label">Headers</FieldLegend>
      <FieldDescription>
        Headers that every request to the destination gets, such as a token. Their values are
        secrets: Postfly does not show them again. See{" "}
        <GuideLink href={HEADERS_GUIDE}>which headers a destination can have</GuideLink>.
      </FieldDescription>

      {unreadable ? (
        <div className="grid justify-items-start gap-2 text-sm">
          <p>
            Postfly cannot read the headers of this destination: they were stored with another
            encryption key, or changed in the database. Take them all away, and set them again after
            that.
          </p>
          {form.noHeaders ? (
            <>
              <p className="text-muted-foreground">
                All headers are taken away when the changes are saved.
              </p>
              <Button
                type="button"
                variant="outline"
                size="sm"
                onClick={() => onChange({ ...form, noHeaders: false })}
              >
                <Undo2Icon aria-hidden="true" />
                Keep them
              </Button>
            </>
          ) : (
            <Button
              type="button"
              variant="outline"
              size="sm"
              onClick={() => onChange({ ...form, noHeaders: true })}
            >
              Take them all away
            </Button>
          )}
        </div>
      ) : (
        <>
          {form.known.length > 0 || form.added.length > 0 ? (
            <ul className="grid gap-2" aria-label="The headers of the destination">
              {form.known.map((header) => (
                <li
                  key={`known-${header.name}`}
                  aria-label={header.name}
                  className="flex flex-wrap items-center gap-2"
                >
                  <code
                    className={
                      header.removed
                        ? "w-full font-mono text-xs text-muted-foreground line-through sm:w-48"
                        : "w-full truncate font-mono text-xs sm:w-48"
                    }
                    title={header.name}
                  >
                    {header.name}
                  </code>
                  {header.removed ? (
                    <>
                      <span className="flex-1 text-sm text-muted-foreground">
                        Taken away when the changes are saved.
                      </span>
                      <Button
                        type="button"
                        variant="outline"
                        size="sm"
                        onClick={() => onChange(changeKnown(form, header.name, { removed: false }))}
                      >
                        <Undo2Icon aria-hidden="true" />
                        Keep
                        <span className="sr-only"> {header.name}</span>
                      </Button>
                    </>
                  ) : (
                    <>
                      <Input
                        type="password"
                        autoComplete="off"
                        aria-label={`New value of ${header.name}`}
                        placeholder="Keeps its value"
                        className="min-w-0 flex-1 font-mono"
                        value={header.value}
                        onChange={(event) =>
                          onChange(changeKnown(form, header.name, { value: event.target.value }))
                        }
                      />
                      <Button
                        type="button"
                        variant="outline"
                        size="sm"
                        onClick={() => onChange(changeKnown(form, header.name, { removed: true }))}
                      >
                        Remove
                        <span className="sr-only"> {header.name}</span>
                      </Button>
                    </>
                  )}
                </li>
              ))}
              {form.added.map((header, index) => (
                <li
                  key={`added-${header.key}`}
                  aria-label={`New ${numbered(index)}`}
                  className="flex flex-wrap items-center gap-2"
                >
                  <Input
                    autoComplete="off"
                    aria-label={`Name of ${numbered(index)}`}
                    placeholder="X-Api-Key"
                    className="w-full font-mono sm:w-48"
                    value={header.name}
                    onChange={(event) =>
                      onChange(changeAdded(form, header.key, { name: event.target.value }))
                    }
                  />
                  <Input
                    type="password"
                    autoComplete="off"
                    aria-label={`Value of ${numbered(index)}`}
                    placeholder="Its value"
                    className="min-w-0 flex-1 font-mono"
                    value={header.value}
                    onChange={(event) =>
                      onChange(changeAdded(form, header.key, { value: event.target.value }))
                    }
                  />
                  <Button
                    type="button"
                    variant="ghost"
                    size="icon-sm"
                    aria-label={`Leave out ${numbered(index)}`}
                    onClick={() => onChange(dropAdded(form, header.key))}
                  >
                    <XIcon aria-hidden="true" />
                  </Button>
                </li>
              ))}
            </ul>
          ) : null}
          <div>
            <Button type="button" variant="outline" size="sm" onClick={add}>
              <PlusIcon aria-hidden="true" />
              Add a header
            </Button>
          </div>
        </>
      )}
      <FieldError>{error}</FieldError>
    </FieldSet>
  )
}
