import { AppShell } from "@/components/app-shell"

/** The pages for the signed-in admin. The sign-in and the setup are outside, in `(auth)`. */
export default function AppLayout({ children }: Readonly<{ children: React.ReactNode }>) {
  return <AppShell>{children}</AppShell>
}
