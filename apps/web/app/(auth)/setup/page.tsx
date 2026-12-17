import type { Metadata } from "next"

import { SetupForm } from "@/components/login-form"

export const metadata: Metadata = { title: "Setup" }

export default function SetupPage() {
  return <SetupForm />
}
