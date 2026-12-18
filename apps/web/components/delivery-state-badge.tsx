import {
  CircleCheckIcon,
  CircleXIcon,
  ClockIcon,
  FunnelXIcon,
  type LucideIcon,
  RotateCwIcon,
  SendHorizontalIcon,
} from "lucide-react"

import { Badge } from "@workspace/ui/components/badge"
import { cn } from "@workspace/ui/lib/utils"

import { type DeliveryState, STATE_LABELS } from "@/lib/deliveries/states"

const STONE =
  "border-stone-200 bg-stone-100 text-stone-700 dark:border-stone-700 dark:bg-stone-800 dark:text-stone-300"

/**
 * What a state looks like. The colors say nothing that the icon and the words do not say too:
 * amber is next to the orange of Postfly, and not everybody tells red from green. Orange is
 * for Postfly and for what the admin does, never for a state.
 */
const LOOKS: Record<DeliveryState, { icon: LucideIcon; className: string }> = {
  PENDING: { icon: ClockIcon, className: STONE },
  FILTERED: { icon: FunnelXIcon, className: STONE },
  IN_FLIGHT: {
    icon: SendHorizontalIcon,
    className:
      "border-sky-200 bg-sky-50 text-sky-800 dark:border-sky-900 dark:bg-sky-950 dark:text-sky-300",
  },
  RETRYING: {
    icon: RotateCwIcon,
    className:
      "border-amber-200 bg-amber-50 text-amber-800 dark:border-amber-900 dark:bg-amber-950 dark:text-amber-300",
  },
  SUCCEEDED: {
    icon: CircleCheckIcon,
    className:
      "border-emerald-200 bg-emerald-50 text-emerald-800 dark:border-emerald-900 dark:bg-emerald-950 dark:text-emerald-300",
  },
  // Not the `destructive` token: as text on its own tint it has a contrast of 4:1, and text
  // needs 4.5:1. This red is as dark as the colors of the other states.
  FAILED: {
    icon: CircleXIcon,
    className:
      "border-red-200 bg-red-50 text-red-800 dark:border-red-900 dark:bg-red-950 dark:text-red-300",
  },
}

/**
 * A state of a delivery as a badge: an icon, words and a color.
 *
 * @param children other words than the name of the state, such as "2/3 succeeded"
 */
export function DeliveryStateBadge({
  state,
  children,
  className,
}: {
  state: DeliveryState
  children?: React.ReactNode
  className?: string
}) {
  const { icon: Icon, className: look } = LOOKS[state]
  return (
    <Badge variant="outline" data-state={state} className={cn(look, className)}>
      <Icon aria-hidden="true" />
      {children ?? STATE_LABELS[state]}
    </Badge>
  )
}
