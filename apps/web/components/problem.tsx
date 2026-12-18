import { Button } from "@workspace/ui/components/button"

import { apiProblem, messageOf } from "@/lib/api/errors"

/**
 * What stands in the place of something that the API did not give: its words, and a way to ask
 * again. What the API refused it refuses again, so only a request that got no answer can be
 * tried again.
 *
 * @param children other ways out, such as a link back to a list
 */
export function Problem({
  error,
  onRetry,
  children,
}: {
  error: unknown
  onRetry: () => void
  children?: React.ReactNode
}) {
  const refused = apiProblem(error) !== undefined
  return (
    <div role="alert" className="flex flex-col items-start gap-3 text-sm">
      <p>{messageOf(error)}</p>
      {refused && !children ? null : (
        <div className="flex flex-wrap gap-2">
          {refused ? null : (
            <Button variant="outline" size="sm" onClick={onRetry}>
              Try again
            </Button>
          )}
          {children}
        </div>
      )}
    </div>
  )
}
