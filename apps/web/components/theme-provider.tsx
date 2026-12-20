"use client"

import * as React from "react"
import { ThemeProvider as NextThemesProvider } from "next-themes"

/** The theme of the page. It is chosen in the user menu, and no key switches it. */
function ThemeProvider({ children, ...props }: React.ComponentProps<typeof NextThemesProvider>) {
  return (
    <NextThemesProvider
      attribute="class"
      defaultTheme="system"
      enableSystem
      disableTransitionOnChange
      {...props}
    >
      {children}
    </NextThemesProvider>
  )
}

export { ThemeProvider }
