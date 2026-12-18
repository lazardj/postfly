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

/**
 * The name of the thing that a step stands for. Until the API has said it, and if the API
 * knows no such thing, the step says what the address has.
 */
function NameOf({ named, otherwise }: { named: Named; otherwise: string }) {
  // The question of the page of the thing, so it is asked once for both.
  const source = $api.useQuery("get", "/api/sources/{id}", {
    params: { path: { id: named.id } },
  })
  return source.data && !source.isError ? source.data.name : otherwise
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
