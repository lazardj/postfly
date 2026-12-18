import { CircleCheckIcon, CirclePauseIcon } from "lucide-react"

import { Badge } from "@workspace/ui/components/badge"

/** Whether a destination gets its deliveries, as a badge: an icon, a word and a color. */
export function DestinationStatus({ paused }: { paused: boolean }) {
  return paused ? (
    <Badge
      variant="outline"
      className="border-stone-200 bg-stone-100 text-stone-700 dark:border-stone-700 dark:bg-stone-800 dark:text-stone-300"
    >
      <CirclePauseIcon aria-hidden="true" />
      Paused
    </Badge>
  ) : (
    <Badge
      variant="outline"
      className="border-emerald-200 bg-emerald-50 text-emerald-800 dark:border-emerald-900 dark:bg-emerald-950 dark:text-emerald-300"
    >
      <CircleCheckIcon aria-hidden="true" />
      Active
    </Badge>
  )
}
