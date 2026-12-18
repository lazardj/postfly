"use client"

import Link from "next/link"
import { usePathname, useSearchParams } from "next/navigation"
import { Fragment } from "react"

import {
  Breadcrumb,
  BreadcrumbItem,
  BreadcrumbLink,
  BreadcrumbList,
  BreadcrumbPage,
  BreadcrumbSeparator,
} from "@workspace/ui/components/breadcrumb"

import { $api } from "@/lib/api/query"
import { breadcrumbs, type Named } from "@/lib/navigation"

/** What a step says until the API has said the name, and if the API knows no such thing. */
type Otherwise = { id: string; otherwise: string }

// Each asks the question of the page of its thing, so that it is asked once for both.

function SourceName({ id, otherwise }: Otherwise) {
  const source = $api.useQuery("get", "/api/sources/{id}", { params: { path: { id } } })
  return source.data && !source.isError ? source.data.name : otherwise
}

function DestinationName({ id, otherwise }: Otherwise) {
  const destination = $api.useQuery("get", "/api/destinations/{id}", { params: { path: { id } } })
  return destination.data && !destination.isError ? destination.data.name : otherwise
}

/** The name of the thing that a step stands for. */
function NameOf({ named, otherwise }: { named: Named; otherwise: string }) {
  return named.kind === "source" ? (
    <SourceName id={named.id} otherwise={otherwise} />
  ) : (
    <DestinationName id={named.id} otherwise={otherwise} />
  )
}

/**
 * Where the visitor is, from the address of the page. It reads the query string, so it stands
 * inside a `Suspense`, as a page that is built ahead asks for.
 */
export function AppBreadcrumbs() {
  const crumbs = breadcrumbs(usePathname(), useSearchParams().toString())

  return (
    <Breadcrumb>
      <BreadcrumbList>
        {crumbs.map((crumb, index) => (
          <Fragment key={crumb.title}>
            {index > 0 ? <BreadcrumbSeparator /> : null}
            <BreadcrumbItem>
              {crumb.href ? (
                <BreadcrumbLink render={<Link href={crumb.href} />}>{crumb.title}</BreadcrumbLink>
              ) : (
                <BreadcrumbPage>
                  {crumb.named ? (
                    <NameOf named={crumb.named} otherwise={crumb.title} />
                  ) : (
                    crumb.title
                  )}
                </BreadcrumbPage>
              )}
            </BreadcrumbItem>
          </Fragment>
        ))}
      </BreadcrumbList>
    </Breadcrumb>
  )
}
