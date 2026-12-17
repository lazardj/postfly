/**
 * Two letters for the picture of a user who has no picture, from the name in front of the
 * `@` of an email address: `jane.doe@example.com` gives `JD`, `admin@example.com` gives `AD`.
 */
export function initialsOf(email: string): string {
  const name = email.split("@")[0] ?? ""
  // The parts of a name, as people write them into an address: jane.doe, jane_doe, jane-doe.
  const parts = name.split(/[^\p{L}\p{N}]+/u).filter((part) => part !== "")
  const [first, second] = parts
  if (first === undefined) {
    return "?"
  }
  const letters = second === undefined ? [...first].slice(0, 2) : [[...first][0], [...second][0]]
  return letters.join("").toUpperCase()
}
