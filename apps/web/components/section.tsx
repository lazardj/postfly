/** A part of a page with a heading of its own. */
export function Section({
  id,
  title,
  description,
  children,
}: {
  /** What a link to the section names after `#`. */
  id?: string
  title: string
  description?: React.ReactNode
  children: React.ReactNode
}) {
  return (
    <section id={id} aria-label={title} className="grid gap-3">
      <div className="grid gap-1">
        <h2 className="text-sm font-medium">{title}</h2>
        {description ? <p className="text-sm text-muted-foreground">{description}</p> : null}
      </div>
      {children}
    </section>
  )
}
