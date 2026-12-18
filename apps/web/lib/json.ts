/** The characters that JSON allows between its tokens. */
const SPACE = new Set([" ", "\t", "\n", "\r"])

/** What ends a number, `true`, `false` or `null`. */
const AFTER_A_WORD = new Set([...SPACE, ",", "]", "}"])

/**
 * A JSON text laid out for reading: a line for every member and every element, two spaces
 * deeper for every level. `null` if the text is not JSON.
 *
 * Only the space between the tokens changes. Every string and every number is the one that
 * was sent, character for character. A parser that read the text and wrote it again would
 * round a number of 20 digits, keep one of two members with the same name, and write an
 * escaped character out: the page would then show a body that nobody sent.
 */
export function prettyJson(text: string): string | null {
  try {
    JSON.parse(text)
  } catch {
    return null
  }
  // From here on the text is known to be JSON, so every token is where it has to be.
  const out: string[] = []
  let depth = 0
  const line = () => `\n${"  ".repeat(depth)}`
  let at = 0
  while (at < text.length) {
    const char = text.charAt(at)
    if (SPACE.has(char)) {
      at += 1
    } else if (char === '"') {
      // A string: to its closing quote, past what a backslash escapes.
      let end = at + 1
      while (text.charAt(end) !== '"') {
        end += text.charAt(end) === "\\" ? 2 : 1
      }
      out.push(text.slice(at, end + 1))
      at = end + 1
    } else if (char === "{" || char === "[") {
      let next = at + 1
      while (SPACE.has(text.charAt(next))) {
        next += 1
      }
      const closing = text.charAt(next)
      if (closing === "}" || closing === "]") {
        // Nothing in it: it stays in its line.
        out.push(char, closing)
        at = next + 1
      } else {
        depth += 1
        out.push(char, line())
        at += 1
      }
    } else if (char === "}" || char === "]") {
      depth -= 1
      out.push(line(), char)
      at += 1
    } else if (char === ",") {
      out.push(",", line())
      at += 1
    } else if (char === ":") {
      out.push(": ")
      at += 1
    } else {
      // A number, `true`, `false` or `null`, as it is written.
      let end = at
      while (end < text.length && !AFTER_A_WORD.has(text.charAt(end))) {
        end += 1
      }
      out.push(text.slice(at, end))
      at = end
    }
  }
  return out.join("")
}
