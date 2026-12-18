import { cn } from "@workspace/ui/lib/utils"

import { CopyButton } from "@/components/copy-button"

/**
 * A text for a program, such as a URL or a command, in a box of its own, with a button that
 * copies it.
 *
 * @param label what the box is called, for whoever does not see it
 * @param what what the button copies, in the words of `CopyButton`: "the URL"
 * @param wrapped whether a long line goes on in the next one. A command keeps its lines, and
 *     its box scrolls.
 */
export function CodeBlock({
  label,
  what,
  text,
  wrapped = false,
}: {
  label: string
  what: string
  text: string
  wrapped?: boolean
}) {
  return (
    <div className="flex items-start gap-2">
      <pre
        // With the keyboard too: a box that scrolls has to take the focus for that.
        tabIndex={wrapped ? undefined : 0}
        aria-label={label}
        className={cn(
          // As wide as its place and no wider, however long its lines are: what is in the
          // box does not count for the width of anything around it (`contain`).
          "flex-1 overflow-x-auto rounded-lg border bg-muted/40 px-3 py-2 font-mono text-xs leading-5 contain-inline-size outline-none focus-visible:ring-3 focus-visible:ring-ring/50",
          wrapped && "wrap-anywhere whitespace-pre-wrap"
        )}
      >
        {text}
      </pre>
      <CopyButton text={text} what={what} />
    </div>
  )
}
