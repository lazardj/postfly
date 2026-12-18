"use client"

import { createColumnHelper } from "@tanstack/react-table"
import Link from "next/link"

import { CopyButton } from "@/components/copy-button"
import { type DataColumn, tableParts } from "@/components/data-table"
import { EnabledStatus } from "@/components/enabled-status"
import { lacksSecret, NoSecret } from "@/components/sources/source-status"
import type { components } from "@/lib/api/schema"
import { sourcePath } from "@/lib/navigation"
import { ingestUrl } from "@/lib/sources/example"
import { verifierName } from "@/lib/sources/verifiers"

/** A source of the list, with what its row shows and the source does not say. */
export interface SourceRow {
  source: components["schemas"]["SourceView"]
  /** The address of Postfly, once the API has said it. */
  publicUrl: string | undefined
}

const column = createColumnHelper<typeof tableParts, SourceRow>()

/** The columns of the list of sources. A constant, as the table asks for. */
export const SOURCE_COLUMNS: DataColumn<SourceRow>[] = column.columns([
  column.display({
    id: "name",
    header: "Name",
    cell: ({ row }) => (
      <Link
        href={sourcePath(row.original.source.id)}
        className="block max-w-64 truncate font-medium text-orange-700 underline-offset-4 hover:underline dark:text-orange-400"
        title={row.original.source.name}
      >
        {row.original.source.name}
      </Link>
    ),
  }),
  column.display({
    id: "url",
    header: "URL",
    cell: ({ row }) => {
      const { source, publicUrl } = row.original
      if (publicUrl === undefined) {
        // The end of the URL, until the API has said where Postfly is.
        return <code className="font-mono text-xs text-muted-foreground">/in/{source.slug}</code>
      }
      const url = ingestUrl(publicUrl, source.slug)
      return (
        <span className="flex items-center gap-2">
          <code className="block max-w-80 truncate font-mono text-xs" title={url}>
            {url}
          </code>
          <CopyButton text={url} what={`the URL of ${source.name}`} />
        </span>
      )
    },
  }),
  column.display({
    id: "verifier",
    header: "Verifier",
    cell: ({ row }) => (
      <span className="flex items-center gap-2 whitespace-nowrap">
        {verifierName(row.original.source.verifier)}
        {lacksSecret(row.original.source) ? <NoSecret /> : null}
      </span>
    ),
  }),
  column.display({
    id: "status",
    header: "Status",
    cell: ({ row }) => <EnabledStatus enabled={row.original.source.enabled} />,
  }),
])
