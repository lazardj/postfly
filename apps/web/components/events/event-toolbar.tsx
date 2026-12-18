"use client"

import { PauseIcon, PlayIcon, SearchIcon, XIcon } from "lucide-react"

import { Button } from "@workspace/ui/components/button"
import { Input } from "@workspace/ui/components/input"
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
} from "@workspace/ui/components/select"

import type { components } from "@/lib/api/schema"
import { DELIVERY_STATES, STATE_LABELS } from "@/lib/deliveries/states"
import { type EventFilters, isNarrowed, NO_FILTERS, RANGES } from "@/lib/events/filters"

type Source = components["schemas"]["SourceView"]

/** One of the things to choose from. `null` stands for "do not narrow by this". */
interface Choice {
  label: string
  value: string | null
}

const STATES: Choice[] = [
  { label: "Any state", value: null },
  ...DELIVERY_STATES.map((state) => ({ label: STATE_LABELS[state], value: state })),
]

const TIMES: Choice[] = [
  { label: "Any time", value: null },
  ...RANGES.map((range) => ({ label: range.label, value: range.value })),
]

/**
 * The sources to choose from, and the one that the address names if it is not among them: the
 * list of sources is not there yet, or it has no such source.
 */
function sourceChoices(sources: Source[] | undefined, chosen: string | null): Choice[] {
  const known = (sources ?? []).map((source) => ({ label: source.name, value: source.id }))
  const missing = chosen !== null && !known.some((source) => source.value === chosen)
  return [
    { label: "All sources", value: null },
    ...known,
    // Never the id itself: a name that is on its way is not worth a line of digits.
    ...(missing ? [{ label: sources ? "Unknown source" : "…", value: chosen }] : []),
  ]
}

/** A filter with a few values to choose from. */
function Filter({
  label,
  choices,
  value,
  onChange,
}: {
  label: string
  choices: Choice[]
  value: string | null
  onChange: (value: string | null) => void
}) {
  return (
    <Select items={choices} value={value} onValueChange={onChange}>
      <SelectTrigger aria-label={label} size="sm" className="max-w-56">
        <SelectValue />
      </SelectTrigger>
      <SelectContent>
        {choices.map((choice) => (
          <SelectItem key={choice.value ?? ""} value={choice.value}>
            {choice.label}
          </SelectItem>
        ))}
      </SelectContent>
    </Select>
  )
}

/**
 * What stands above the list of events: the search, the filters, and the switch for the
 * updates of the list.
 *
 * @param sources the sources to choose from, once the API has said which there are
 * @param note what there is to say about the updates, such as that the last one failed
 */
export function EventToolbar({
  filters,
  narrow,
  sources,
  paused,
  onPause,
  note,
}: {
  filters: EventFilters
  narrow: (change: Partial<EventFilters>) => void
  sources: Source[] | undefined
  paused: boolean
  onPause: (paused: boolean) => void
  note: string
}) {
  return (
    <div className="flex flex-wrap items-center gap-2">
      {/* A group for whoever does not see that these belong together. It has no box of its
          own, so its parts are laid out as parts of the row. */}
      <div role="group" aria-label="Filters" className="contents">
        <form
          role="search"
          className="relative w-full sm:w-72"
          onSubmit={(event) => {
            event.preventDefault()
            const typed = String(new FormData(event.currentTarget).get("q") ?? "")
            // Spaces around an id that was copied from somewhere would find nothing.
            narrow({ q: typed.trim() || null })
          }}
        >
          <SearchIcon
            aria-hidden="true"
            className="pointer-events-none absolute top-1/2 left-2.5 size-4 -translate-y-1/2 text-muted-foreground"
          />
          <Input
            // What is typed belongs to the field until it is sent. A search that changed
            // elsewhere, such as one that was cleared, starts the field over.
            key={filters.q ?? ""}
            name="q"
            type="search"
            defaultValue={filters.q ?? ""}
            aria-label="Search events"
            placeholder="Id, dedupe key or header value"
            className="h-8 pl-8"
          />
        </form>
        <Filter
          label="Source"
          choices={sourceChoices(sources, filters.source)}
          value={filters.source}
          onChange={(source) => narrow({ source })}
        />
        <Filter
          label="State"
          choices={STATES}
          value={filters.state}
          onChange={(state) => narrow({ state })}
        />
        <Filter
          label="Time"
          choices={TIMES}
          value={filters.range}
          onChange={(range) => narrow({ range: range as EventFilters["range"] })}
        />
        {isNarrowed(filters) ? (
          <Button variant="ghost" size="sm" onClick={() => narrow(NO_FILTERS)}>
            <XIcon aria-hidden="true" />
            Clear filters
          </Button>
        ) : null}
      </div>
      <div className="ml-auto flex items-center gap-2">
        <span role="status" className="text-xs text-muted-foreground">
          {note}
        </span>
        <Button variant="outline" size="sm" onClick={() => onPause(!paused)}>
          {paused ? <PlayIcon aria-hidden="true" /> : <PauseIcon aria-hidden="true" />}
          {paused ? "Resume" : "Pause"}
        </Button>
      </div>
    </div>
  )
}
