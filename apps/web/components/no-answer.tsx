import { Button } from "@workspace/ui/components/button"

import { messageOf } from "@/lib/api/errors"

/** What stands in the place of a page or a form when the API did not say who is signed in. */
export function NoAnswer({ error, onRetry }: { error: unknown; onRetry: () => void }) {
  return (
    <div role="alert" className="flex flex-col items-start gap-3 text-sm">
      <p>{messageOf(error)}</p>
      <Button variant="outline" size="sm" onClick={onRetry}>
        Try again
      </Button>
    </div>
  )
}
