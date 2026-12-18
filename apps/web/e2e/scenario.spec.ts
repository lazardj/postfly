import { expect, test } from "@playwright/test"

import { ADMIN } from "./support/admin"
import { authPage } from "./support/auth"
import { connectionPages } from "./support/connections"
import { startDestination, unique } from "./support/data"
import { destinationPages } from "./support/destinations"
import { eventPage } from "./support/event"
import { eventList } from "./support/events"
import { shell } from "./support/shell"
import { run, sourcePages } from "./support/sources"

/** How long a page takes at most to show what changed: it asks again every 5 seconds. */
const NEXT_LOOK = { timeout: 15_000 }

/**
 * The way of a webhook, as an admin sees it: from the sender, through Postfly, to the service
 * that it is for, and again when that service was down. The admin was set up through the setup
 * page before (`admin.setup.ts`). Everything else happens on the pages of the web UI, and the
 * webhooks are sent with the `curl` command that the page of the source shows.
 */
test("a webhook goes from its sender to its destination, and again", async ({ page }) => {
  test.setTimeout(120_000)
  let service = await startDestination()
  const source = unique("Shop")
  const destination = unique("Orders service")
  const sources = sourcePages(page)
  const destinations = destinationPages(page)
  const connections = connectionPages(page)
  const events = eventList(page)
  const event = eventPage(page)

  /** The request that the page of the source shows, to try it with. */
  let command = ""
  /** Sends the webhook of the example, and gives the id of the event that Postfly stored. */
  const sendWebhook = () => (JSON.parse(run(command)) as { id: string }).id

  try {
    await test.step("sign in", async () => {
      await page.goto("/events")
      await expect(page).toHaveURL(/\/login\?next=/)
      const form = authPage(page)
      await form.email.fill(ADMIN.email)
      await form.password.fill(ADMIN.password)
      await form.login.click()
      await expect(page).toHaveURL(/\/events$/)
    })

    // The first link to a new thing is the one in the header. An empty list has another one.
    await test.step("create a source", async () => {
      await shell(page).item("Sources").click()
      await sources.newSource.first().click()
      await sources.name.fill(source)
      await sources.create.click()
      await expect(shell(page).heading).toHaveText(source)
      command = (await sources.example.textContent()) ?? ""
      expect(command).toMatch(/^curl /)
    })

    await test.step("create a destination", async () => {
      await shell(page).item("Destinations").click()
      await destinations.newDestination.first().click()
      await destinations.name.fill(destination)
      await destinations.url.fill(service.url("/ok"))
      await destinations.create.click()
      await expect(shell(page).heading).toHaveText(destination)
    })

    await test.step("connect them, with a retry every second", async () => {
      await shell(page).item("Connections").click()
      await connections.newConnection.first().click()
      await connections.choose(connections.source, source)
      await connections.choose(connections.destination, destination)
      await connections.maxAttempts.fill("20")
      await connections.schedule.fill("1s")
      await connections.jitter.fill("0")
      await connections.create.click()
      await expect(shell(page).heading).toHaveText(`${source} → ${destination}`)
    })

    const first = await test.step("send a webhook with curl, and see it delivered", async () => {
      const id = sendWebhook()
      await shell(page).item("Events").click()
      await events.row(id).getByRole("link").click()
      await expect(event.id).toHaveText(id)
      await expect(event.fact("Source")).toHaveText(source)
      await expect(event.state(1)).toHaveText("Succeeded", NEXT_LOOK)
      await expect(event.attempts(1)).toHaveCount(1)
      await expect(event.attempts(1)).toContainText("Status 200")
      expect(service.received("/ok")).toHaveLength(1)
      return id
    })

    const second = await test.step("stop the destination, and see the retries", async () => {
      const { port } = service
      await service.close()
      const id = sendWebhook()
      expect(id).not.toBe(first)
      await shell(page).item("Events").click()
      await events.row(id).getByRole("link").click()
      await expect(event.state(1)).toHaveText("Retrying", NEXT_LOOK)
      await expect.poll(() => event.attempts(1).count(), NEXT_LOOK).toBeGreaterThanOrEqual(2)
      await expect(event.attempts(1).first()).toContainText("No answer")

      // Up again, where it was.
      service = await startDestination(port)
      return id
    })

    await test.step("see the next retry delivered", async () => {
      await expect(event.state(1)).toHaveText("Succeeded", NEXT_LOOK)
      await expect(event.attempts(1).last()).toContainText("Status 200")
      expect(service.received("/ok")).toHaveLength(1)
    })

    await test.step("replay the event, and see a new delivery", async () => {
      await event.replay.click()
      await event.confirm.click()
      await expect(event.dialog).toHaveCount(0)

      await expect(event.all).toHaveCount(2)
      await expect(event.delivery(2)).toContainText("Replay of #1")
      await expect(event.state(2)).toHaveText("Succeeded", NEXT_LOOK)
      // The first delivery stays as it was.
      await expect(event.state(1)).toHaveText("Succeeded")
      expect(service.received("/ok")).toHaveLength(2)
      expect(service.received("/ok")[1]?.headers["postfly-event-id"]).toBe(second)
    })
  } finally {
    await service.close()
  }
})
