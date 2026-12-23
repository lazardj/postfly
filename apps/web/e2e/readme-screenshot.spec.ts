import { createHmac, randomBytes } from "node:crypto"
import { fileURLToPath } from "node:url"

import { expect, test } from "@playwright/test"

import { signIn } from "./support/admin"
import {
  createConnection,
  createDestination,
  createSource,
  deliveryStates,
  sendWebhook,
  startDestination,
} from "./support/data"
import { eventPage } from "./support/event"

/**
 * The screenshot at the top of the README, in the light and in the dark theme: the page of a
 * Stripe webhook, delivered to one destination and tried again at another, down to where its body
 * begins. It is made only when asked for, after a change of the pages:
 *
 *   POSTFLY_SCREENSHOTS=1 pnpm --filter web e2e readme-screenshot
 */
const ASSETS = fileURLToPath(new URL("../../../.github/assets/", import.meta.url))

/** A webhook in the form that Stripe sends, with data that belongs to nobody. */
const BODY = `{
  "id": "evt_3QsDemoPostfly0001",
  "object": "event",
  "api_version": "2025-11-17.clover",
  "created": 1767225600,
  "data": {
    "object": {
      "id": "pi_3QsDemoPostfly0001",
      "object": "payment_intent",
      "amount": 4900,
      "amount_received": 4900,
      "currency": "eur",
      "customer": "cus_DemoPostfly01",
      "description": "Order 1042",
      "metadata": {
        "order_id": "1042"
      },
      "status": "succeeded"
    }
  },
  "livemode": false,
  "type": "payment_intent.succeeded"
}
`

test.skip(!process.env.POSTFLY_SCREENSHOTS, "Made only when POSTFLY_SCREENSHOTS is set.")

test.use({ viewport: { width: 1280, height: 800 }, deviceScaleFactor: 2 })

test("the page of a webhook, for the README", async ({ page }) => {
  const request = page.request
  await signIn(page)
  const destination = await startDestination()
  try {
    const secret = `whsec_${randomBytes(24).toString("hex")}`
    const source = await createSource(request, { name: "Stripe", verifier: "stripe", secret })
    const billing = await createDestination(request, destination.url("/ok"), { name: "Billing" })
    const analytics = await createDestination(request, destination.url("/fail"), {
      name: "Analytics",
    })
    await createConnection(request, source, billing)
    await createConnection(request, source, analytics)

    const time = Math.floor(Date.now() / 1000)
    const signature = createHmac("sha256", secret).update(`${time}.${BODY}`).digest("hex")
    const eventId = await sendWebhook(request, source, BODY, {
      "Content-Type": "application/json; charset=utf-8",
      "Stripe-Signature": `t=${time},v1=${signature}`,
      "User-Agent": "Stripe/1.0 (+https://stripe.com/docs/webhooks)",
    })
    await expect
      .poll(() => deliveryStates(request, eventId), { timeout: 20_000 })
      .toEqual(["RETRYING", "SUCCEEDED"])

    for (const colorScheme of ["light", "dark"] as const) {
      await page.emulateMedia({ colorScheme })
      await page.goto(`/events/view?id=${eventId}`)
      await expect(eventPage(page).all).toHaveCount(2)
      await expect(page.getByRole("status")).toHaveCount(0)
      await page.evaluate(() => document.fonts.ready)
      const body = await eventPage(page).body.boundingBox()
      expect(body).not.toBeNull()
      const height = Math.floor(body!.y)
      await page.screenshot({
        path: `${ASSETS}screenshot-${colorScheme}.png`,
        clip: { x: 0, y: 0, width: page.viewportSize()!.width, height },
      })
    }
  } finally {
    await destination.close()
  }
})
