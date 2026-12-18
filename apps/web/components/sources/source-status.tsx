import { TriangleAlertIcon } from "lucide-react"

import { Badge } from "@workspace/ui/components/badge"

import type { components } from "@/lib/api/schema"
import { checksSignature } from "@/lib/sources/verifiers"

type Source = components["schemas"]["SourceView"]

/** Whether a source checks a signature and has no secret to check it with. */
export function lacksSecret(source: Pick<Source, "verifier" | "secretSet">): boolean {
  return checksSignature(source.verifier) && !source.secretSet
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
