import type { Verifier } from "@/lib/sources/verifiers"

const Header = ({ children }: { children: string }) => (
  <code className="font-mono text-xs">{children}</code>
)

/**
 * What to do at the provider for each verifier, and what Postfly checks. A verifier that the
 * list of the app gets needs its words here: the type says so.
 */
const NOTES: Record<Verifier, React.ReactNode> = {
  none: (
    <>
      Postfly stores every request that arrives at the URL of the source. The slug is all that
      protects it, so leave the slug to Postfly, which makes one that cannot be guessed.
    </>
  ),
  github: (
    <>
      On GitHub, open the settings of the repository or the organization, go to Webhooks and add a
      webhook. Its payload URL is the URL of this source. Its secret is the secret of this source:
      the same text in both places. Postfly checks the signature in the{" "}
      <Header>X-Hub-Signature-256</Header> header.
    </>
  ),
  stripe: (
    <>
      In the Stripe Dashboard, add a webhook endpoint with the URL of this source. Stripe then shows
      the signing secret of the endpoint, which starts with <Header>whsec_</Header>. Enter it as the
      secret of this source. Postfly checks the signature and the timestamp in the{" "}
      <Header>Stripe-Signature</Header> header.
    </>
  ),
  hmac: (
    <>
      For a sender that signs the body of its webhooks with a secret that you share with it. Name
      the header that has the signature, and how the sender writes it. Postfly checks that the
      header has the HMAC of the body.
    </>
  ),
}

/** The words about a verifier, or nothing for one that the app does not know. */
export function VerifierNotes({ verifier }: { verifier: string }) {
  return verifier in NOTES ? <>{NOTES[verifier as Verifier]}</> : null
}
