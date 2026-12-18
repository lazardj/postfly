/**
 * Puts a text on the clipboard.
 *
 * @return whether the browser let it
 */
export async function copyText(text: string): Promise<boolean> {
  try {
    if (navigator.clipboard?.writeText) {
      await navigator.clipboard.writeText(text)
      return true
    }
  } catch {
    // The browser refused. The older way may still work.
  }
  return copyBySelection(text)
}

/**
 * The way to copy that there was before the clipboard of the browser: select the text in a
 * field and ask for the selection to be copied.
 *
 * A page that is not served over HTTPS has no other way, and a Postfly in a local network is
 * such a page.
 */
function copyBySelection(text: string): boolean {
  const focused = document.activeElement
  const field = document.createElement("textarea")
  field.value = text
  field.readOnly = true
  // Out of sight, and without moving the page to it.
  field.style.position = "fixed"
  field.style.top = "0"
  field.style.opacity = "0"
  document.body.append(field)
  field.select()
  try {
    return document.execCommand("copy")
  } catch {
    return false
  } finally {
    field.remove()
    if (focused instanceof HTMLElement) {
      focused.focus()
    }
  }
}
