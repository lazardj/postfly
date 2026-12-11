import { Badge } from "@workspace/ui/components/badge"
import { Button } from "@workspace/ui/components/button"

import { Logo } from "@/components/logo"
import { ThemeToggle } from "@/components/theme-toggle"

// Placeholder until the admin UI exists. Its only job is to show that the theme works.
export default function Page() {
  return (
    <div className="flex min-h-svh flex-col">
      <header className="flex h-14 items-center justify-between border-b px-6">
        <Logo />
        <ThemeToggle />
      </header>
      <main className="flex max-w-md flex-col items-start gap-4 p-6 text-sm">
        <div className="flex items-center gap-2">
          <h1 className="text-base font-medium">Webhook gateway</h1>
          <Badge variant="secondary">Placeholder</Badge>
        </div>
        <p className="text-muted-foreground">
          The admin UI is not built yet. This page shows that the theme works: the logo, a primary
          button and a badge, in light and dark.
        </p>
        <Button>Primary button</Button>
      </main>
    </div>
  )
}
