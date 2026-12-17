import { expect, test as setup } from "@playwright/test"

import { ADMIN, send } from "./support/admin"

setup("the new instance gets its admin", async ({ request }) => {
  const before = await (await request.get("/api/auth/session")).json()
  expect(before, "a Postfly that nobody has set up yet").toEqual({
    setupRequired: true,
    user: null,
  })

  const created = await (await send(request, "POST", "/api/auth/setup", ADMIN)).json()

  expect(created.setupRequired).toBe(false)
  expect(created.user.email).toBe(ADMIN.email)
})
