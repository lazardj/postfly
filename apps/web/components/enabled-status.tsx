import { CircleCheckIcon, CircleSlashIcon } from "lucide-react"

import { Badge } from "@workspace/ui/components/badge"

/**
 * Whether a thing does its work, such as a source that takes webhooks or a connection that
 * passes them on, as a badge: an icon, a word and a color.
 */
export function EnabledStatus({ enabled }: { enabled: boolean }) {
  return enabled ? (
    <Badge
      variant="outline"
      className="border-emerald-200 bg-emerald-50 text-emerald-800 dark:border-emerald-900 dark:bg-emerald-950 dark:text-emerald-300"
    >
      <CircleCheckIcon aria-hidden="true" />
      Enabled
    </Badge>
  ) : (
    <Badge
      variant="outline"
      className="border-stone-200 bg-stone-100 text-stone-700 dark:border-stone-700 dark:bg-stone-800 dark:text-stone-300"
    >
      <CircleSlashIcon aria-hidden="true" />
      Disabled
    </Badge>
  )
}
