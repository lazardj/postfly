import type { paths } from "../api/schema"
import { prettyJson } from "../json"

/**
 * The largest body that the page of an event loads and shows: 1 MiB, which is the largest
 * webhook that Postfly takes unless it is set up otherwise. A larger one is there to save.
 */
export const SHOWN_BODY_LIMIT = 1024 * 1024

/** What the page of an event shows of a body. */
export type BodyView =
  | { kind: "empty" }
  /** A text, and the same laid out for reading if it is JSON. */
  | { kind: "text"; text: string; pretty: string | null }
  /** Bytes that are no text. */
  | { kind: "binary" }

/**
 * Whether a text has what a text does not have: a control character other than the tab, the
 * line ends and the form feed. Bytes with one of them are read as UTF-8 without an error, and
 * are no text for that.
 */
function hasControlCharacter(text: string): boolean {
  for (let at = 0; at < text.length; at += 1) {
    const code = text.charCodeAt(at)
    if (code < 0x09 || (code > 0x0d && code < 0x20)) {
      return true
    }
  }
  return false
}

/**
 * What to show of the bytes of a body. A body is text if it is UTF-8, whatever its sender
 * called it: the page shows it as text and as nothing else.
 */
export function bodyView(bytes: ArrayBuffer): BodyView {
  if (bytes.byteLength === 0) {
    return { kind: "empty" }
  }
  let text: string
  try {
    text = new TextDecoder("utf-8", { fatal: true }).decode(bytes)
  } catch {
    return { kind: "binary" }
  }
  if (hasControlCharacter(text)) {
    return { kind: "binary" }
  }
  return { kind: "text", text, pretty: prettyJson(text) }
}

const BODY_PATH = "/api/events/{id}/body" satisfies keyof paths

/**
 * The address of the body of an event, for a link that saves it as a file. The API answers it
 * as a file to save, with a name of its own, whatever the body is.
 */
export function bodyUrl(eventId: string): string {
  return BODY_PATH.replace("{id}", encodeURIComponent(eventId))
}
