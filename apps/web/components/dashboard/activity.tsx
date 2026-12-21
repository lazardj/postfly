"use client"

import { CircleAlertIcon, CircleCheckIcon, type LucideIcon, UnplugIcon } from "lucide-react"
import Link from "next/link"
import { useMemo } from "react"
import {
  Bar,
  BarChart,
  CartesianGrid,
  Rectangle,
  type RectangleProps,
  XAxis,
  YAxis,
} from "recharts"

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
  ChartLegend,
  ChartLegendContent,
  ChartTooltip,
  ChartTooltipContent,
} from "@workspace/ui/components/chart"
import { Field, FieldLabel } from "@workspace/ui/components/field"
import { Skeleton } from "@workspace/ui/components/skeleton"
import { cn } from "@workspace/ui/lib/utils"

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
  type AttemptBar,
  attemptBars,
  browserTimeZone,
  dayStarts,
  firstOf,
  partLabel,
  partSpan,
  partsOf,
  type Period,
  periodLabel,
  PERIODS,
  type Result,
  RESULTS,
  successRate,
  topOf,
  totalAttempts,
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

/**
 * What a result of an attempt looks like: its icon, and its color as a class of the icon and as
 * the variables of the chart. The colors are those of a state (`DeliveryStateBadge`): emerald
 * for what succeeded, amber for a warning, red for what failed. They are never by themselves:
 * the icons and the words say it too. Tailwind writes out the variable of a color only for a
 * class that uses it, so the class of the icon keeps the variable of the chart there.
 */
const RESULT_LOOKS: Record<
  Result,
  { icon: LucideIcon; className: string; theme: { light: string; dark: string } }
> = {
  succeeded: {
    icon: CircleCheckIcon,
    className: "text-emerald-600 dark:text-emerald-400",
    theme: { light: "var(--color-emerald-600)", dark: "var(--color-emerald-400)" },
  },
  otherStatus: {
    icon: CircleAlertIcon,
    className: "text-amber-500 dark:text-amber-300",
    theme: { light: "var(--color-amber-500)", dark: "var(--color-amber-300)" },
  },
  noAnswer: {
    icon: UnplugIcon,
    className: "text-red-600 dark:text-red-500",
    theme: { light: "var(--color-red-600)", dark: "var(--color-red-500)" },
  },
}

/** The series of the chart of the attempts, one for each result. */
const ATTEMPTS_CHART: ChartConfig = Object.fromEntries(
  RESULTS.map((result) => [
    result.key,
    { label: result.label, theme: RESULT_LOOKS[result.key].theme },
  ])
)

const count = (value: number) => value.toLocaleString("en-US")

/**
 * The words of the axes, in the color of muted text. Recharts writes its own gray into their
 * style, which the classes of `ChartContainer` do not reach with Recharts 3.11.
 */
const AXIS_TEXT = { fill: "var(--muted-foreground)" }

/** The corners of the top of a bar, the end of its data. Its foot stands on the axis. */
const ROUND_TOP: [number, number, number, number] = [4, 4, 0, 0]

/**
 * Around every bar and every part of one, a line in the color of the card: 2 pixels between
 * two bars and between the results that are stacked in one.
 */
const GAP = { stroke: "var(--card)", strokeWidth: 2 }

/** What the section says about itself, with the time zone once the browser has said it. */
function description(timeZone?: string) {
  const where = timeZone ? `${timeZone}, the time zone` : "the time zone"
  return `What came in and how it was sent, by the hours and the days of ${where} of this browser.`
}

/** The places of the cards while what they show is on its way. */
function Loading() {
  return (
    <div role="status" aria-label="Loading the activity" className="grid gap-4 lg:grid-cols-3">
      <Skeleton className="h-80 rounded-xl lg:col-span-2" />
      <Skeleton className="h-80 rounded-xl" />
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
 * What came in during a period that the address names, and how it was sent, counted by the
 * API in the hours or the days of the time zone of the browser (`/api/stats/activity`): the
 * webhooks of each part and of each source, and what the attempts of each part came to. The
 * API is asked again every 30 seconds, as the parts move on.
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
          <Attempts activity={activity.data} period={period} className="lg:col-span-2" />
          <SuccessRate activity={activity.data} period={period} />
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

/** A part of the period, as the bars of a chart have it. */
interface PartBar {
  start: string
  end: string
}

/**
 * A chart with a bar for each part of the period, and the time of the part under it. The
 * tooltip of a bar says the whole part and its numbers. The bars themselves are the children.
 *
 * It is hidden from screen readers: a `PartsTable` says the same.
 *
 * @param legend whether there is more than one series, which a legend names
 */
function PartsChart({
  config,
  bars,
  period,
  timeZone,
  legend = false,
  children,
}: {
  config: ChartConfig
  bars: PartBar[]
  period: Period
  timeZone: string
  legend?: boolean
  children: React.ReactNode
}) {
  const zone = { timeZone }
  // The series in the legend and in the tooltip in the order of the configuration, which is
  // that of the list beside the chart. Recharts would sort them by their names.
  const inOrder = (item: { dataKey?: unknown }) => Object.keys(config).indexOf(String(item.dataKey))
  return (
    <ChartContainer
      config={config}
      className={cn("aspect-auto w-full", legend ? "h-64" : "h-56")}
      aria-hidden
    >
      <BarChart data={bars} barCategoryGap={0} accessibilityLayer={false}>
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
          ticks={period === "7d" ? dayStarts(bars, timeZone) : undefined}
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
          itemSorter={inOrder}
          content={
            <ChartTooltipContent
              labelFormatter={(_, payload) => {
                const bar = payload[0]?.payload as PartBar | undefined
                return bar ? partSpan(bar, period, zone) : null
              }}
              formatter={(value, name, item) => (
                <div className="flex w-full items-center gap-2">
                  {legend ? (
                    <span
                      className="size-2.5 shrink-0 rounded-[2px]"
                      style={{ background: item.color }}
                    />
                  ) : null}
                  <span className="text-muted-foreground">{config[String(name)]?.label}</span>
                  <span className="ml-auto pl-4 font-mono font-medium text-foreground tabular-nums">
                    {count(Number(value))}
                  </span>
                </div>
              )}
            />
          }
        />
        {legend ? <ChartLegend content={<ChartLegendContent />} itemSorter={inOrder} /> : null}
        {children}
      </BarChart>
    </ChartContainer>
  )
}

/** What a chart says when its period has nothing to draw. */
function NoBars({ children }: { children: React.ReactNode }) {
  return (
    <p className="flex h-56 items-center justify-center rounded-lg border border-dashed text-sm text-muted-foreground">
      {children}
    </p>
  )
}

/** The numbers of a chart as a table, for those who do not see the chart. */
function PartsTable<Row extends PartBar>({
  caption,
  columns,
  bars,
  period,
  timeZone,
}: {
  caption: string
  columns: { label: string; value: (bar: Row) => number }[]
  bars: Row[]
  period: Period
  timeZone: string
}) {
  // A table is as wide as its cells, whatever its own width says. Its box would make the page
  // wider than a phone, and the box around it hides that.
  return (
    <div className="sr-only">
      <table>
        <caption>{caption}</caption>
        <thead>
          <tr>
            <th scope="col">Time</th>
            {columns.map((column) => (
              <th key={column.label} scope="col">
                {column.label}
              </th>
            ))}
          </tr>
        </thead>
        <tbody>
          {bars.map((bar) => (
            <tr key={bar.start}>
              <th scope="row">{partSpan(bar, period, { timeZone })}</th>
              {columns.map((column) => (
                <td key={column.label}>{count(column.value(bar))}</td>
              ))}
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  )
}

const WEBHOOK_COLUMNS = [{ label: "Webhooks", value: (bar: WebhookBar) => bar.webhooks }]

const ATTEMPT_COLUMNS = RESULTS.map((result) => ({
  label: result.label,
  value: (bar: AttemptBar) => bar[result.key],
}))

/** The webhooks of each part of the period, as a bar for each. One series has no legend. */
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
  const webhooks = `${count(total)} ${total === 1 ? "webhook" : "webhooks"}`
  // The parts are those of the time zone that the API cut them by.
  const parts = { period, timeZone: activity.timeZone }

  return (
    <Region
      title="Webhooks"
      description={`${webhooks} in the ${periodLabel(period).toLowerCase()}, ${partsOf(period)}.`}
      className={className}
    >
      {total === 0 ? (
        <NoBars>No webhook came in.</NoBars>
      ) : (
        <PartsChart config={WEBHOOKS_CHART} bars={bars} {...parts}>
          <Bar dataKey="webhooks" fill="var(--color-webhooks)" radius={ROUND_TOP} {...GAP} />
        </PartsChart>
      )}
      <PartsTable
        caption={`Webhooks ${partsOf(period)}`}
        columns={WEBHOOK_COLUMNS}
        bars={bars}
        {...parts}
      />
    </Region>
  )
}

/**
 * The part of a stacked bar that a result has, with the round corners when it is on top: the
 * results above it have no attempts in the part.
 */
function segmentOf(result: Result) {
  return function Segment(props: RectangleProps & { payload?: AttemptBar }) {
    const { payload, ...rectangle } = props
    const top = payload !== undefined && topOf(payload) === result
    return <Rectangle {...rectangle} radius={top ? ROUND_TOP : 0} />
  }
}

const SEGMENTS = Object.fromEntries(RESULTS.map((result) => [result.key, segmentOf(result.key)]))

/**
 * What the attempts to send a delivery came to in each part of the period, as a bar for each
 * part with the results stacked in it, and a legend that names them.
 */
function Attempts({
  activity,
  period,
  className,
}: {
  activity: Activity
  period: Period
  className?: string
}) {
  const bars = useMemo(() => attemptBars(activity), [activity])
  const total = totalAttempts(activity).all
  const attempts = `${count(total)} ${total === 1 ? "attempt" : "attempts"}`
  const parts = { period, timeZone: activity.timeZone }

  return (
    <Region
      title="Delivery attempts"
      description={`${attempts} in the ${periodLabel(period).toLowerCase()}, ${partsOf(period)}.`}
      className={className}
    >
      {total === 0 ? (
        <NoBars>No delivery was attempted.</NoBars>
      ) : (
        <PartsChart config={ATTEMPTS_CHART} bars={bars} legend {...parts}>
          {RESULTS.map((result) => (
            <Bar
              key={result.key}
              dataKey={result.key}
              stackId="attempts"
              fill={`var(--color-${result.key})`}
              shape={SEGMENTS[result.key]}
              {...GAP}
            />
          ))}
        </PartsChart>
      )}
      <PartsTable
        caption={`Delivery attempts ${partsOf(period)}`}
        columns={ATTEMPT_COLUMNS}
        bars={bars}
        {...parts}
      />
    </Region>
  )
}

/**
 * How many of the attempts of the period succeeded, as one number, and what all of them came
 * to, each result with its icon, its words and its number.
 */
function SuccessRate({ activity, period }: { activity: Activity; period: Period }) {
  const total = totalAttempts(activity)
  const rate = successRate(total)
  const attempts = `${count(total.all)} ${total.all === 1 ? "attempt" : "attempts"}`

  return (
    <Region
      title="Success rate"
      description={`Of the ${attempts} in the ${periodLabel(period).toLowerCase()}.`}
    >
      {rate === null ? (
        <p className="text-sm text-muted-foreground">No delivery was attempted.</p>
      ) : (
        <div className="grid gap-4">
          <p className="flex items-baseline gap-2">
            <span className="text-3xl font-semibold tracking-tight tabular-nums">{rate}</span>
            <span className="text-sm text-muted-foreground">succeeded</span>
          </p>
          <ul className="grid gap-3 text-sm">
            {RESULTS.map((result) => {
              const { icon: Icon, className } = RESULT_LOOKS[result.key]
              return (
                <li key={result.key} className="grid grid-cols-[auto_1fr_auto] gap-x-2 gap-y-0.5">
                  <Icon aria-hidden className={cn("mt-0.5 size-4", className)} />
                  <span className="font-medium">{result.label}</span>
                  <span className="tabular-nums">{count(total[result.key])}</span>
                  <span className="col-span-2 col-start-2 text-xs text-muted-foreground">
                    {result.caption}
                  </span>
                </li>
              )
            })}
          </ul>
        </div>
      )}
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
