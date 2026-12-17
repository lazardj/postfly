"use client"

import {
  BookOpenIcon,
  ChevronsUpDownIcon,
  ExternalLinkIcon,
  KeyRoundIcon,
  LogOutIcon,
  SunMoonIcon,
} from "lucide-react"
import Link from "next/link"
import { useTheme } from "next-themes"
import { toast } from "sonner"

import { Avatar, AvatarFallback } from "@workspace/ui/components/avatar"
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuGroup,
  DropdownMenuItem,
  DropdownMenuLabel,
  DropdownMenuRadioGroup,
  DropdownMenuRadioItem,
  DropdownMenuSeparator,
  DropdownMenuSub,
  DropdownMenuSubContent,
  DropdownMenuSubTrigger,
  DropdownMenuTrigger,
} from "@workspace/ui/components/dropdown-menu"
import {
  SidebarMenu,
  SidebarMenuButton,
  SidebarMenuItem,
  useSidebar,
} from "@workspace/ui/components/sidebar"

import { messageOf } from "@/lib/api/errors"
import { $api } from "@/lib/api/query"
import { SIGN_IN_PATH, type User } from "@/lib/auth/guard"
import { initialsOf } from "@/lib/auth/user"
import { API_KEYS_PATH, DOCS_URL } from "@/lib/navigation"

const THEMES = [
  { value: "light", title: "Light" },
  { value: "dark", title: "Dark" },
  { value: "system", title: "System" },
]

/** The admin who is signed in, with a picture made of their initials. */
function Who({ user }: { user: User }) {
  return (
    <>
      <Avatar>
        <AvatarFallback>{initialsOf(user.email)}</AvatarFallback>
      </Avatar>
      <div className="grid flex-1 text-left text-sm leading-tight">
        <span className="truncate font-medium">{user.email}</span>
        <span className="truncate text-xs text-muted-foreground">Admin</span>
      </div>
    </>
  )
}

/** The foot of the sidebar: who is signed in, and the menu with the theme and the sign-out. */
export function NavUser({ user }: { user: User }) {
  const { isMobile, setOpenMobile } = useSidebar()
  const { theme, setTheme } = useTheme()
  const logout = $api.useMutation("post", "/api/auth/logout", {
    // A whole new page, so that nothing that the admin saw stays in memory.
    onSuccess: () => window.location.assign(SIGN_IN_PATH),
    onError: (error) => toast.error(messageOf(error)),
  })

  return (
    <SidebarMenu>
      <SidebarMenuItem>
        <DropdownMenu>
          <DropdownMenuTrigger
            render={<SidebarMenuButton size="lg" className="aria-expanded:bg-muted" />}
          >
            <Who user={user} />
            <ChevronsUpDownIcon className="ml-auto size-4" />
          </DropdownMenuTrigger>
          <DropdownMenuContent
            className="w-fit min-w-56"
            side={isMobile ? "bottom" : "right"}
            align="end"
            sideOffset={4}
          >
            <DropdownMenuGroup>
              <DropdownMenuLabel className="p-0 font-normal">
                <div className="flex items-center gap-2 px-1 py-1.5 text-left text-sm">
                  <Who user={user} />
                </div>
              </DropdownMenuLabel>
            </DropdownMenuGroup>
            <DropdownMenuSeparator />
            <DropdownMenuGroup>
              <DropdownMenuSub>
                <DropdownMenuSubTrigger>
                  <SunMoonIcon />
                  Theme
                </DropdownMenuSubTrigger>
                <DropdownMenuSubContent>
                  <DropdownMenuRadioGroup value={theme} onValueChange={setTheme}>
                    {THEMES.map(({ value, title }) => (
                      <DropdownMenuRadioItem key={value} value={value}>
                        {title}
                      </DropdownMenuRadioItem>
                    ))}
                  </DropdownMenuRadioGroup>
                </DropdownMenuSubContent>
              </DropdownMenuSub>
              <DropdownMenuItem
                render={<Link href={API_KEYS_PATH} onClick={() => setOpenMobile(false)} />}
              >
                <KeyRoundIcon />
                API keys
              </DropdownMenuItem>
              <DropdownMenuItem render={<a href={DOCS_URL} target="_blank" rel="noreferrer" />}>
                <BookOpenIcon />
                Documentation
                <ExternalLinkIcon className="ml-auto text-muted-foreground" />
                <span className="sr-only">(opens in a new tab)</span>
              </DropdownMenuItem>
            </DropdownMenuGroup>
            <DropdownMenuSeparator />
            <DropdownMenuItem disabled={logout.isPending} onClick={() => logout.mutate({})}>
              <LogOutIcon />
              Log out
            </DropdownMenuItem>
          </DropdownMenuContent>
        </DropdownMenu>
      </SidebarMenuItem>
    </SidebarMenu>
  )
}
