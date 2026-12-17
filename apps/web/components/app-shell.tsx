"use client"

import { useEffect } from "react"

import { Button } from "@workspace/ui/components/button"
import { Separator } from "@workspace/ui/components/separator"
import { SidebarInset, SidebarProvider, SidebarTrigger } from "@workspace/ui/components/sidebar"
import { Skeleton } from "@workspace/ui/components/skeleton"

import { AppBreadcrumbs } from "@/components/app-breadcrumbs"
import { AppSidebar } from "@/components/app-sidebar"
import { useSession } from "@/hooks/use-session"
import { useSidebarOpen } from "@/hooks/use-sidebar-open"
import { messageOf } from "@/lib/api/errors"
import { redirectFor } from "@/lib/auth/guard"

/** What stands in the place of a page until it is known who is signed in. */
function PageSkeleton() {
  return (
    <div role="status" aria-label="Loading" className="flex flex-col gap-4">
      <div className="grid gap-2">
        <Skeleton className="h-6 w-40" />
        <Skeleton className="h-4 w-72 max-w-full" />
      </div>
      <Skeleton className="h-64 w-full" />
    </div>
  )
}

/** What stands in the place of a page when the API did not say who is signed in. */
function NoAnswer({ error, onRetry }: { error: unknown; onRetry: () => void }) {
  return (
    <div role="alert" className="flex flex-col items-start gap-3 text-sm">
      <p>{messageOf(error)}</p>
      <Button variant="outline" size="sm" onClick={onRetry}>
        Try again
      </Button>
    </div>
  )
}

/**
 * The frame of every page for the signed-in admin: the sidebar, and a header with the button
 * that folds the sidebar and with the breadcrumbs.
 *
 * It asks the API who is signed in. Until the answer is there, the frame shows gray bars and no
 * page. A visitor who is not signed in is sent to the sign-in page and comes back to where they
 * were, and everybody is sent to the setup while the instance has no admin.
 */
export function AppShell({ children }: { children: React.ReactNode }) {
  const session = useSession()
  const [open, setOpen] = useSidebarOpen()
  const answer = session.data
  const user = answer && !answer.setupRequired ? answer.user : null

  useEffect(() => {
    if (!answer) {
      return
    }
    const { pathname, search, hash } = window.location
    const elsewhere = redirectFor(answer, pathname + search + hash)
    if (elsewhere) {
      // A whole new page, and not a step of the router of Next.js: nothing that an admin saw
      // here stays in memory, and the address is the one that was written, slashes and all.
      window.location.replace(elsewhere)
    }
  }, [answer])

  return (
    <SidebarProvider open={open} onOpenChange={setOpen}>
      <AppSidebar user={user} />
      <SidebarInset>
        <header className="flex h-16 shrink-0 items-center gap-2 transition-[width,height] ease-linear group-has-data-[collapsible=icon]/sidebar-wrapper:h-12">
          <div className="flex items-center gap-2 px-4">
            <SidebarTrigger className="-ml-1" />
            <Separator
              orientation="vertical"
              className="mr-2 data-vertical:h-4 data-vertical:self-auto"
            />
            {user ? <AppBreadcrumbs /> : <Skeleton className="h-4 w-24" />}
          </div>
        </header>
        <div className="flex flex-1 flex-col gap-4 p-4 pt-0">
          {user ? (
            children
          ) : session.isError ? (
            <NoAnswer error={session.error} onRetry={() => void session.refetch()} />
          ) : (
            <PageSkeleton />
          )}
        </div>
      </SidebarInset>
    </SidebarProvider>
  )
}
