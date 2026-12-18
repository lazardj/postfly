import { TriangleAlertIcon } from "lucide-react"
import Link from "next/link"

import { Skeleton } from "@workspace/ui/components/skeleton"

import { CodeBlock } from "@/components/code-block"
import { Problem } from "@/components/problem"
import { lacksSecret } from "@/components/sources/source-status"
import type { components } from "@/lib/api/schema"
import { PUBLIC_URL_GUIDE } from "@/lib/navigation"
import { curlExample, ingestUrl } from "@/lib/sources/example"
import { checksSignature } from "@/lib/sources/verifiers"

type Source = components["schemas"]["SourceView"]

const LINK = "text-orange-700 underline-offset-4 hover:underline dark:text-orange-400"

/** A line about something that keeps the source from storing webhooks. */
function Warning({ children }: { children: React.ReactNode }) {
  return (
    // An icon and words, and the amber of a state that asks for a look.
    <p className="flex items-start gap-1.5 text-sm text-amber-800 dark:text-amber-300">
      <TriangleAlertIcon aria-hidden="true" className="mt-0.5 size-4 shrink-0" />
      <span>{children}</span>
    </p>
  )
}

/** How the request of the example is signed, in a few words. */
const SIGNED_AS: Record<string, string> = {
  github: "as GitHub signs",
  stripe: "as Stripe signs",
  hmac: "as this source expects",
}

/**
 * Where the webhooks of a source go, and a request to try the source with.
 *
 * @param instance the answer of the API to where Postfly is: the URL starts with it
 */
export function SendTo({
  source,
  instance,
}: {
  source: Source
  instance: { data?: { publicUrl: string }; error: unknown; refetch: () => unknown }
}) {
  const publicUrl = instance.data?.publicUrl
  if (publicUrl === undefined) {
    return instance.error ? (
      <Problem error={instance.error} onRetry={() => void instance.refetch()} />
    ) : (
      <div role="status" aria-label="Loading the URL" className="grid gap-2">
        <Skeleton className="h-9 w-full" />
        <Skeleton className="h-20 w-full" />
      </div>
    )
  }
  const url = ingestUrl(publicUrl, source.slug)
  const example = curlExample(url, source)
  const signed = checksSignature(source.verifier)
  return (
    <div className="grid gap-4">
      <div className="grid gap-2">
        <CodeBlock label="The URL of the source" what="the URL" text={url} wrapped />
        <p className="text-sm text-muted-foreground">
          The URL starts with the address that Postfly is set up with. If senders reach Postfly at
          another one, set{" "}
          <a href={PUBLIC_URL_GUIDE} target="_blank" rel="noreferrer" className={LINK}>
            POSTFLY_PUBLIC_URL
          </a>
          .
        </p>
        {source.enabled ? null : (
          <Warning>
            The source is not enabled, so it answers every webhook with 404 and stores nothing.
          </Warning>
        )}
        {lacksSecret(source) ? (
          <Warning>
            The source has no secret, so it refuses every webhook. Give it one in the settings
            below.
          </Warning>
        ) : null}
      </div>
      <div className="grid gap-2">
        <h3 className="text-sm font-medium">Send a test request</h3>
        {example === null ? (
          <p className="text-sm text-muted-foreground">
            Postfly has no example for the verifier of this source.
          </p>
        ) : (
          <>
            <p className="text-sm text-muted-foreground">
              Run this in a terminal
              {signed ? (
                <>
                  , with the secret of the source in its first line. It signs the request{" "}
                  {SIGNED_AS[source.verifier] ?? "for this source"}, with openssl
                </>
              ) : null}
              . Postfly answers with the id of the event, which is then among{" "}
              <Link href={`/events?source=${encodeURIComponent(source.id)}`} className={LINK}>
                the events of this source
              </Link>
              .
            </p>
            <CodeBlock label="A request to try the source with" what="the command" text={example} />
            {source.dedupeMode === "body_hash" ? (
              <p className="text-sm text-muted-foreground">
                This source knows a webhook by its body, so it stores this request once. Change the
                body to send another one.
              </p>
            ) : null}
          </>
        )}
      </div>
    </div>
  )
}
