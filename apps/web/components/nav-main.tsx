"use client"

import Link from "next/link"
import { usePathname } from "next/navigation"

import {
  SidebarGroup,
  SidebarMenu,
  SidebarMenuBadge,
  SidebarMenuButton,
  SidebarMenuItem,
  useSidebar,
} from "@workspace/ui/components/sidebar"

import { isActive, type NavItem } from "@/lib/navigation"

/**
 * A group of pages in the sidebar, each with a link. The item of the page that the visitor is
 * at, or below, is marked as the current one.
 *
 * @param counts what to write next to an item, by its path: how many deliveries failed
 */
export function NavMain({
  items,
  counts = {},
  className,
}: {
  items: readonly NavItem[]
  counts?: Record<string, { label: string; meaning: string } | null>
  className?: string
}) {
  const pathname = usePathname()
  const { setOpenMobile } = useSidebar()

  return (
    <SidebarGroup className={className}>
      <SidebarMenu>
        {items.map((item) => {
          const active = isActive(item.href, pathname)
          const count = counts[item.href]
          return (
            <SidebarMenuItem key={item.href}>
              <SidebarMenuButton
                isActive={active}
                // Down to icons, the sidebar has no room for a number, so the tooltip has it.
                tooltip={count ? `${item.title} (${count.label})` : item.title}
                render={
                  <Link
                    href={item.href}
                    aria-current={active ? "page" : undefined}
                    // On a phone the sidebar lies over the page, so a choice closes it.
                    onClick={() => setOpenMobile(false)}
                  />
                }
              >
                <item.icon />
                <span>{item.title}</span>
              </SidebarMenuButton>
              {count ? (
                <SidebarMenuBadge>
                  <span aria-hidden="true">{count.label}</span>
                  <span className="sr-only">{count.meaning}</span>
                </SidebarMenuBadge>
              ) : null}
            </SidebarMenuItem>
          )
        })}
      </SidebarMenu>
    </SidebarGroup>
  )
}
