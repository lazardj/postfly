import { CircleCheckIcon, CircleSlashIcon, TriangleAlertIcon } from "lucide-react"

import { Badge } from "@workspace/ui/components/badge"

import type { components } from "@/lib/api/schema"
import { checksSignature } from "@/lib/sources/verifiers"

type Source = components["schemas"]["SourceView"]

/** Whether a source checks a signature and has no secret to check it with. */
export function lacksSecret(source: Pick<Source, "verifier" | "secretSet">): boolean {
  return checksSignature(source.verifier) && !source.secretSet
}

/** Whether a source takes webhooks, as a badge: an icon, a word and a color. */
export function SourceStatus({ enabled }: { enabled: boolean }) {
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

/** The note that a source refuses every webhook because it has no secret. */
export function NoSecret() {
  return (
    <Badge
      variant="outline"
      className="border-amber-200 bg-amber-50 text-amber-800 dark:border-amber-900 dark:bg-amber-950 dark:text-amber-300"
    >
      <TriangleAlertIcon aria-hidden="true" />
      No secret
    </Badge>
  )
}
