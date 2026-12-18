/**
 * A number as the API takes one: `5`, not `"5"`. What was typed and is no whole number goes as
 * it is, so that the API says what is wrong with it. A form has no rules of its own about what
 * a value must be like.
 */
export function numberOr(typed: string): number | string {
  return /^-?\d{1,15}$/.test(typed.trim()) ? Number(typed.trim()) : typed
}

/**
 * The number that a text is, with a part after the point or not, or nothing if it is none.
 * `1000`, `1000.0`, `1e3`, `.5` and `-2` are numbers, `1 000`, `0x10` and `five` are not.
 */
export function numberIn(typed: string): number | undefined {
  const text = typed.trim()
  return /^-?(\d+\.?\d*|\.\d+)([eE][+-]?\d+)?$/.test(text) && Number.isFinite(Number(text))
    ? Number(text)
    : undefined
}

/**
 * A number as the API takes one, with a part after the point or not: `0.2`, not `"0.2"`. What
 * was typed and is no number goes as it is, so that the API says what is wrong with it.
 */
export function decimalOr(typed: string): number | string {
  return numberIn(typed) ?? typed
}
