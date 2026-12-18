import type { Page } from "@playwright/test"

/**
 * Whether a text is anywhere in the memory of the scripts of a page: in what the app keeps,
 * and in what React keeps of the last time that it drew the page. It looks at everything that
 * is left after the browser has thrown away what nothing holds. Chromium only.
 */
export async function inMemory(page: Page, text: string): Promise<boolean> {
  const session = await page.context().newCDPSession(page)
  const chunks: string[] = []
  session.on("HeapProfiler.addHeapSnapshotChunk", ({ chunk }) => chunks.push(chunk))
  await session.send("HeapProfiler.collectGarbage")
  await session.send("HeapProfiler.takeHeapSnapshot", { reportProgress: false })
  await session.detach()
  // The texts of a snapshot are written as JSON.
  return chunks.join("").includes(JSON.stringify(text).slice(1, -1))
}

/** Tells the page that its window has the focus back, as after a look at another tab. */
export const comeBack = (page: Page) =>
  page.evaluate(() => window.dispatchEvent(new Event("visibilitychange")))

/** What is on the clipboard, which all tests share. */
export const copied = (page: Page) => page.evaluate(() => navigator.clipboard.readText())

/**
 * Puts something else on the clipboard, so that what a test finds there afterwards is what it
 * copied, and not what the test before it left.
 */
export const forget = (page: Page) =>
  page.evaluate(() => navigator.clipboard.writeText("something else"))

/**
 * The window of a small phone, 360 pixels wide, as many Android phones are. A row that has to
 * fit whole is tried there: Chromium on Linux, where CI runs, draws text a few pixels wider than
 * on a Mac, and a row that only just fits a wider phone on a Mac scrolls there.
 */
export const SMALL_PHONE = { width: 360, height: 800 }

/** Whether the page is wider than its window, so that it scrolls sideways. */
export const scrollsSideways = (page: Page) =>
  page.evaluate(() => document.documentElement.scrollWidth > window.innerWidth)
