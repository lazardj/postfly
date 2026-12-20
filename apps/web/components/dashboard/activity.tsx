"use client"

import Link from "next/link"
import { useMemo } from "react"
import { Bar, BarChart, CartesianGrid, XAxis, YAxis } from "recharts"

import {
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
} from "@workspace/ui/components/card"
import {
  type ChartConfig,
  ChartContainer,
  ChartTooltip,
  ChartTooltipContent,
} from "@workspace/ui/components/chart"
import { Field, FieldLabel } from "@workspace/ui/components/field"
import { Skeleton } from "@workspace/ui/components/skeleton"

import { Choose } from "@/components/choose"
import { TEXT_LINK } from "@/components/guide-link"
import { Problem } from "@/components/problem"
import { Section } from "@/components/section"
import { usePeriod } from "@/hooks/use-period"
import { apiProblem } from "@/lib/api/errors"
import { $api } from "@/lib/api/query"
import {
  type Activity,
  ACTIVITY_REFRESH,
  asPeriod,
  browserTimeZone,
  dayStarts,
  firstOf,
  partLabel,
  partSpan,
  partsOf,
  type Period,
  periodLabel,
  PERIODS,
  totalWebhooks,
  type WebhookBar,
  webhookBars,
  webhooksBySource,
} from "@/lib/dashboard/activity"
import { sourcePath } from "@/lib/navigation"

/** How many sources the list by source names. What the others received is one line. */
const SHOWN_SOURCES = 5

const CHOICES = PERIODS.map((period) => ({ label: period.label, value: period.value }))

/** The one series of the chart of the webhooks, in the orange of Postfly. */
const WEBHOOKS_CHART = {
  webhooks: { label: "Webhooks", color: "var(--chart-1)" },
} as const satisfies ChartConfig

const count = (value: number) => value.toLocaleString("en-US")

/**
 * The words of the axes, in the color of muted text. Recharts writes its own gray into their
 * style, which the classes of `ChartContainer` do not reach with Recharts 3.11.
 */
const AXIS_TEXT = { fill: "var(--muted-foreground)" }

/** What the section says about itself, with the time zone once the browser has said it. */
function description(timeZone?: string) {
  return timeZone
    ? `What came in, by the hours and the days of ${timeZone}, the time zone of this browser.`
    : "What came in, by the hours and the days of the time zone of this browser."
}

/** The places of the cards while what they show is on its way. */
function Loading() {
  return (
    <div role="status" aria-label="Loading the activity" className="grid gap-4 lg:grid-cols-3">
      <Skeleton className="h-80 rounded-xl lg:col-span-2" />
      <Skeleton className="h-80 rounded-xl" />
    </div>
  )
}

/** The activity while the page does not have its address yet: it is built ahead. */
export function ActivitySkeleton() {
  return (
    <Section title="Activity" description={description()}>
      <Skeleton className="h-8 w-56" />
      <Loading />
    </Section>
  )
}

/**
 * What came in during a period that the address names, counted by the API in the hours or the
 * days of the time zone of the browser (`/api/stats/activity`): the webhooks of each part, and
 * those of each source. The API is asked again every 30 seconds, as the parts move on.
 */
export function ActivityOverview() {
  const [period, choose] = usePeriod()
  const timeZone = browserTimeZone()
  const activity = $api.useQuery(
    "get",
    "/api/stats/activity",
    { params: { query: { period, timeZone } } },
    {
      // What the API refused, such as a time zone that it does not know, it would refuse again.
      refetchInterval: (query) => (apiProblem(query.state.error) ? false : ACTIVITY_REFRESH),
    }
  )

  return (
    <Section title="Activity" description={description(timeZone)}>
      <Field orientation="horizontal" className="w-fit">
        <FieldLabel htmlFor="period">Period</FieldLabel>
        <Choose
          id="period"
          choices={CHOICES}
          value={period}
          onChange={(value) => choose(asPeriod(value))}
          className="sm:w-48"
        />
      </Field>
      {activity.data ? (
        <div className="grid gap-4 lg:grid-cols-3">
          <Webhooks activity={activity.data} period={period} className="lg:col-span-2" />
          <BySource activity={activity.data} period={period} />
        </div>
      ) : activity.isError ? (
        <Problem error={activity.error} onRetry={() => void activity.refetch()} />
      ) : (
        <Loading />
      )}
    </Section>
  )
}

/** A card with a heading of its own, which names the region that it is. */
function Region({
  title,
  description,
  className,
  children,
}: {
  title: string
  description: string
  className?: string
  children: React.ReactNode
}) {
  return (
    <Card role="region" aria-label={title} className={className}>
      <CardHeader>
        <CardTitle role="heading" aria-level={3}>
          {title}
        </CardTitle>
        <CardDescription>{description}</CardDescription>
      </CardHeader>
      <CardContent>{children}</CardContent>
    </Card>
  )
}

/**
 * The webhooks of each part of the period, as a bar for each. One series has no legend: the
 * heading names it. The same numbers are a table for those who do not see the chart.
 */
function Webhooks({
  activity,
  period,
  className,
}: {
  activity: Activity
  period: Period
  className?: string
}) {
  const bars = useMemo(() => webhookBars(activity), [activity])
  const total = totalWebhooks(activity)
  // The parts are those of the time zone that the API cut them by.
  const zone = { timeZone: activity.timeZone }
  const span = (bar: WebhookBar) => partSpan(bar, period, zone)

  const webhooks = `${count(total)} ${total === 1 ? "webhook" : "webhooks"}`

  return (
    <Region
      title="Webhooks"
      description={`${webhooks} in the ${periodLabel(period).toLowerCase()}, ${partsOf(period)}.`}
      className={className}
    >
      {total === 0 ? (
        <p className="flex h-56 items-center justify-center rounded-lg border border-dashed text-sm text-muted-foreground">
          No webhook came in.
        </p>
      ) : (
        <ChartContainer config={WEBHOOKS_CHART} className="aspect-auto h-56 w-full" aria-hidden>
          <BarChart data={bars} barCategoryGap={2} accessibilityLayer={false}>
            <CartesianGrid vertical={false} />
            <XAxis
              dataKey="start"
              tickLine={false}
              axisLine={false}
              tick={AXIS_TEXT}
              tickMargin={8}
              minTickGap={16}
              // A week has its days under the parts that begin them, and nothing under the
              // others: 6 hours by themselves say little.
              ticks={period === "7d" ? dayStarts(bars, activity.timeZone) : undefined}
              tickFormatter={(start: string) => partLabel(start, period, zone)}
            />
            <YAxis
              allowDecimals={false}
              tick={AXIS_TEXT}
              tickLine={false}
              axisLine={false}
              width="auto"
            />
            <ChartTooltip
              // The part that is pointed at, in the color of muted things and without the
              // outline that Recharts draws around it by itself.
              cursor={{ stroke: "none" }}
              content={
                <ChartTooltipContent
                  labelFormatter={(_, payload) => {
                    const bar = payload[0]?.payload as WebhookBar | undefined
                    return bar ? span(bar) : null
                  }}
                  formatter={(value) => (
                    <div className="flex w-full items-center justify-between gap-4">
                      <span className="text-muted-foreground">Webhooks</span>
                      <span className="font-mono font-medium text-foreground tabular-nums">
                        {count(Number(value))}
                      </span>
                    </div>
                  )}
                />
              }
            />
            <Bar dataKey="webhooks" fill="var(--color-webhooks)" radius={[4, 4, 0, 0]} />
          </BarChart>
        </ChartContainer>
      )}
      <table className="sr-only">
        <caption>Webhooks {partsOf(period)}</caption>
        <thead>
          <tr>
            <th scope="col">Time</th>
            <th scope="col">Webhooks</th>
          </tr>
        </thead>
        <tbody>
          {bars.map((bar) => (
            <tr key={bar.start}>
              <th scope="row">{span(bar)}</th>
              <td>{count(bar.webhooks)}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </Region>
  )
}

/**
 * The sources that received the most webhooks in the period, most first, each a link to its
 * page with a bar of its share of all of them. The others are one line together.
 */
function BySource({ activity, period }: { activity: Activity; period: Period }) {
  const sources = $api.useQuery("get", "/api/sources")
  const totals = useMemo(() => webhooksBySource(activity), [activity])
  const all = totalWebhooks(activity)
  const { first, others } = firstOf(totals, SHOWN_SOURCES)
  const names = sources.data && new Map(sources.data.items.map((s) => [s.id, s.name]))

  const when = periodLabel(period).toLowerCase()

  return (
    <Region title="By source" description={`The sources that received the most in the ${when}.`}>
      {totals.length === 0 ? (
        <p className="text-sm text-muted-foreground">No source received a webhook.</p>
      ) : (
        <ul className="grid gap-3 text-sm">
          {first.map((source) => {
            const name = names ? (names.get(source.sourceId) ?? null) : undefined
            return (
              <li key={source.sourceId} className="grid gap-1.5">
                <div className="flex items-baseline justify-between gap-3">
                  {name === undefined ? (
                    // Not "unknown": the name is on its way.
                    <span className="text-muted-foreground">…</span>
                  ) : (
                    <Link
                      href={sourcePath(source.sourceId)}
                      className={`max-w-60 truncate font-medium ${TEXT_LINK}`}
                      title={name ?? source.sourceId}
                    >
                      {name ?? "Unknown source"}
                    </Link>
                  )}
                  <span className="tabular-nums">{count(source.count)}</span>
                </div>
                <Share part={source.count} of={all} />
              </li>
            )
          })}
          {others.sources > 0 ? (
            <li className="grid gap-1.5">
              <div className="flex items-baseline justify-between gap-3">
                <span className="text-muted-foreground">
                  {others.sources === 1 ? "1 other source" : `${others.sources} other sources`}
                </span>
                <span className="tabular-nums">{count(others.count)}</span>
              </div>
              <Share part={others.count} of={all} />
            </li>
          ) : null}
        </ul>
      )}
    </Region>
  )
}

/** A bar of a share of all the webhooks. The number beside it says it in words. */
function Share({ part, of }: { part: number; of: number }) {
  return (
    <div aria-hidden className="h-1.5 rounded-full bg-muted">
      <div
        className="h-full rounded-full bg-chart-1"
        style={{ width: `${of === 0 ? 0 : (part / of) * 100}%` }}
      />
    </div>
  )
}
