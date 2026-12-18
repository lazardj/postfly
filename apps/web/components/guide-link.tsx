/** The look of a link in a text: orange for what the admin does, dark enough to read. */
export const TEXT_LINK = "text-orange-700 underline-offset-4 hover:underline dark:text-orange-400"

/** A link to a guide in the repository, which opens in a tab of its own. */
export function GuideLink({ href, children }: { href: string; children: React.ReactNode }) {
  return (
    <a href={href} target="_blank" rel="noreferrer" className={TEXT_LINK}>
      {children}
    </a>
  )
}
