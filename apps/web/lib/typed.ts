/**
 * A number as the API takes one: `5`, not `"5"`. What was typed and is no whole number goes as
 * it is, so that the API says what is wrong with it. A form has no rules of its own about what
 * a value must be like.
 */
export function numberOr(typed: string): number | string {
  return /^-?\d{1,15}$/.test(typed.trim()) ? Number(typed.trim()) : typed
}
