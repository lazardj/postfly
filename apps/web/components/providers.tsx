"use client"

import { QueryClientProvider } from "@tanstack/react-query"
import { useState } from "react"

import { Toaster } from "@workspace/ui/components/sonner"
import { TooltipProvider } from "@workspace/ui/components/tooltip"

import { ThemeProvider } from "@/components/theme-provider"
import { createQueryClient } from "@/lib/api/query"

/** What every page of the app stands in: the theme, the cache of the API's answers, the toasts. */
export function Providers({ children }: { children: React.ReactNode }) {
  // One cache for as long as the page lives. It is made here and not at the top of a module, so
  // that the pages that Next.js renders at build time do not share one.
  const [queryClient] = useState(createQueryClient)

  return (
    <ThemeProvider>
      <QueryClientProvider client={queryClient}>
        <TooltipProvider>{children}</TooltipProvider>
        <Toaster />
      </QueryClientProvider>
    </ThemeProvider>
  )
}
