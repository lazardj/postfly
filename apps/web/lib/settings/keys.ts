import type { components } from "../api/schema"

export type ApiKey = components["schemas"]["KeyView"]

/** Whether a key was revoked, and so lets nobody in any more. */
export const isRevoked = (key: ApiKey) => key.revokedAt !== null

/** The start of a key, as the list shows it: what the API keeps of it, and that more follows. */
export const startOf = (key: ApiKey) => `${key.prefix}…`

/** The header that a program sends a key in. */
export const headerOf = (key: string) => `Authorization: Bearer ${key}`

/** What a revocation did, in the words of the page. */
export const revokedMessage = (key: ApiKey) => `${key.name} is revoked.`
