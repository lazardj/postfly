import Link from "next/link"

import { buttonVariants } from "@workspace/ui/components/button"
import { cn } from "@workspace/ui/lib/utils"

type Look = NonNullable<Parameters<typeof buttonVariants>[0]>

/**
 * A link to a page of the app that looks like a button. It is a link, with the role and the
 * keys of a link: a `Button` must not render one.
 */
export function LinkButton({
  variant = "outline",
  size = "sm",
  className,
  ...props
}: React.ComponentProps<typeof Link> & Pick<Look, "variant" | "size">) {
  // Through `cn`, which takes away what the look of the button says twice.
  return <Link className={cn(buttonVariants({ variant, size }), className)} {...props} />
}
