"use client"

import Link from "next/link"

import {
  Sidebar,
  SidebarContent,
  SidebarFooter,
  SidebarGroup,
  SidebarHeader,
  SidebarMenu,
  SidebarMenuButton,
  SidebarMenuItem,
  useSidebar,
} from "@workspace/ui/components/sidebar"
import { Skeleton } from "@workspace/ui/components/skeleton"

import { Logo, Mark } from "@/components/logo"
import { NavMain } from "@/components/nav-main"
import { NavUser } from "@/components/nav-user"
import { $api, REFRESH_INTERVAL } from "@/lib/api/query"
import { HOME_PATH, type User } from "@/lib/auth/guard"
import { countLabel, FAILED_DELIVERIES_PATH, MAIN_NAV, SETTINGS_NAV } from "@/lib/navigation"

/**
 * The head of the sidebar: the logo, and the bird alone when the sidebar is down to icons. It
 * leads to the start. Unlike the items of the pages, it gets no background when the pointer is
 * on it or presses it. The ring of the keyboard's focus stays.
 */
function Brand() {
  const { setOpenMobile } = useSidebar()

  return (
    <SidebarMenu>
      <SidebarMenuItem>
        <SidebarMenuButton
          size="lg"
          className="hover:bg-transparent active:bg-transparent"
          render={<Link href={HOME_PATH} onClick={() => setOpenMobile(false)} />}
        >
          <span className="px-1 group-data-[collapsible=icon]:hidden">
            <Logo />
          </span>
          <span className="hidden group-data-[collapsible=icon]:block">
            <Mark />
          </span>
        </SidebarMenuButton>
      </SidebarMenuItem>
    </SidebarMenu>
  )
}

/** The pages of the sidebar, with the number of failed deliveries at their item. */
function Pages() {
  const stats = $api.useQuery("get", "/api/stats", undefined, {
    refetchInterval: REFRESH_INTERVAL,
  })
  const failed = stats.data?.failed.total
  const label = countLabel(failed)
  const counts = {
    [FAILED_DELIVERIES_PATH]: label
      ? { label, meaning: failed === 1 ? "1 failed delivery" : `${failed} failed deliveries` }
      : null,
  }

  return (
    <nav aria-label="Main" className="contents">
      <NavMain items={MAIN_NAV} counts={counts} />
      <NavMain items={[SETTINGS_NAV]} className="mt-auto" />
    </nav>
  )
}

/** The widths of the gray bars that stand for the pages. Fixed, so every picture is the same. */
const BARS = ["w-24", "w-16", "w-32", "w-20", "w-28", "w-26"]

/** What stands in the place of the pages until it is known who is signed in. */
function PagesSkeleton() {
  return (
    <SidebarGroup aria-hidden="true">
      <div className="flex flex-col gap-1">
        {BARS.map((width) => (
          <div key={width} className="flex h-8 items-center gap-2 px-2">
            <Skeleton className="size-4 shrink-0 rounded-md" />
            <Skeleton className={`h-4 ${width} group-data-[collapsible=icon]:hidden`} />
          </div>
        ))}
      </div>
    </SidebarGroup>
  )
}

function UserSkeleton() {
  return (
    <div aria-hidden="true" className="flex h-12 items-center gap-2 p-2">
      <Skeleton className="size-8 shrink-0 rounded-full group-data-[collapsible=icon]:-ml-2" />
      <Skeleton className="h-4 w-32 group-data-[collapsible=icon]:hidden" />
    </div>
  )
}

/**
 * The sidebar of the app. It collapses to icons, by the button in the header and by the keys.
 * Its edge is no handle: it has no rail, with its cursor of a resize and its click.
 *
 * @param user the admin who is signed in, or `null` while that is not known. The sidebar then
 *     shows gray bars in the place of the pages, and asks the API nothing.
 */
export function AppSidebar({ user }: { user: User | null }) {
  return (
    <Sidebar collapsible="icon">
      <SidebarHeader>
        <Brand />
      </SidebarHeader>
      <SidebarContent>{user ? <Pages /> : <PagesSkeleton />}</SidebarContent>
      <SidebarFooter>{user ? <NavUser user={user} /> : <UserSkeleton />}</SidebarFooter>
    </Sidebar>
  )
}
