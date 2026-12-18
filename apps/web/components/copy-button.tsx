"use client"

import { CheckIcon, CopyIcon } from "lucide-react"
import { useEffect, useRef, useState } from "react"
import { toast } from "sonner"

import { Button } from "@workspace/ui/components/button"

import { copyText } from "@/lib/clipboard"

/** How long the button says that it has copied, in milliseconds. */
const SAID_FOR = 2_000

/** What is said when the browser lets nothing be copied. */
const NOT_COPIED = "The browser did not allow copying. Select the text and copy it by hand."

/**
 * A button that puts a text on the clipboard, and says so for a moment.
 *
 * @param what what is copied, for whoever does not see what the button stands next to: "the
 *     body"
 */
export function CopyButton({ text, what }: { text: string; what: string }) {
  const [copied, setCopied] = useState(false)
  const timer = useRef<ReturnType<typeof setTimeout>>(undefined)
  useEffect(() => () => clearTimeout(timer.current), [])

  const copy = async () => {
    if (!(await copyText(text))) {
      toast.error(NOT_COPIED)
      return
    }
    setCopied(true)
    clearTimeout(timer.current)
    timer.current = setTimeout(() => setCopied(false), SAID_FOR)
  }

  return (
    <Button variant="outline" size="sm" onClick={() => void copy()}>
      {copied ? <CheckIcon aria-hidden="true" /> : <CopyIcon aria-hidden="true" />}
      {copied ? "Copied" : "Copy"}
      <span className="sr-only"> {what}</span>
    </Button>
  )
}
