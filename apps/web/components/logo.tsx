import { cn } from "@workspace/ui/lib/utils"

/**
 * The full Postfly logo, about 24px tall by default.
 *
 * The two files differ only in the color of the wordmark: the bird is the same in both. The
 * one for the other theme is `display: none`, which also hides it from screen readers, so both
 * carry the name and exactly one is announced.
 */
export function Logo({ className }: { className?: string }) {
  return (
    <>
      <img
        src="/brand/postfly-logo-light.svg"
        alt="Postfly"
        width={518}
        height={116}
        className={cn("h-6 w-auto dark:hidden", className)}
      />
      <img
        src="/brand/postfly-logo-dark.svg"
        alt="Postfly"
        width={518}
        height={116}
        className={cn("hidden h-6 w-auto dark:block", className)}
      />
    </>
  )
}

/** The bird without the wordmark, 32px by default. One file is for both themes. */
export function Mark({ className }: { className?: string }) {
  return (
    <img
      src="/brand/postfly-mark.svg"
      alt="Postfly"
      width={112}
      height={112}
      className={cn("size-8", className)}
    />
  )
}
