import * as React from "react"

const MOBILE_BREAKPOINT = 768
const MOBILE = `(max-width: ${MOBILE_BREAKPOINT - 1}px)`

function subscribe(onChange: () => void) {
  const query = window.matchMedia(MOBILE)
  query.addEventListener("change", onChange)
  return () => query.removeEventListener("change", onChange)
}

/**
 * Whether the window is as narrow as a phone. The shadcn CLI generated this hook with an effect
 * that sets state. It reads the media query as an outside store instead, which is what the
 * lint rules of React ask for. A page that Next.js renders at build time is not narrow.
 */
export function useIsMobile() {
  return React.useSyncExternalStore(
    subscribe,
    () => window.matchMedia(MOBILE).matches,
    () => false
  )
}
