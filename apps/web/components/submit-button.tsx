import { Loader2Icon } from "lucide-react"

import { Button } from "@workspace/ui/components/button"

/** The button that sends a form. It is off and turns while the answer is on its way. */
export function SubmitButton({
  busy,
  disabled,
  children,
  ...props
}: React.ComponentProps<typeof Button> & { busy: boolean }) {
  return (
    <Button type="submit" disabled={disabled || busy} {...props}>
      {busy ? <Loader2Icon aria-hidden="true" className="animate-spin" /> : null}
      {children}
    </Button>
  )
}
