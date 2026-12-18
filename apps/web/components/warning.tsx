import { TriangleAlertIcon } from "lucide-react"

/** A line about something that keeps a thing from doing its work, such as a pause. */
export function Warning({ children }: { children: React.ReactNode }) {
  return (
    // An icon and words, and the amber of a state that asks for a look.
    <p className="flex items-start gap-1.5 text-sm text-amber-800 dark:text-amber-300">
      <TriangleAlertIcon aria-hidden="true" className="mt-0.5 size-4 shrink-0" />
      <span>{children}</span>
    </p>
  )
}
