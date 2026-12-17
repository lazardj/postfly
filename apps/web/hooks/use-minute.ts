"use client"

import { useSyncExternalStore } from "react"

import { minuteOf, untilNextMinute } from "@/lib/clock"

/** Tells React at the start of every minute that the time has changed. */
function subscribe(onChange: () => void) {
  let timer: ReturnType<typeof setTimeout>
  const wait = () => {
    timer = setTimeout(() => {
      onChange()
      wait()
    }, untilNextMinute(Date.now()))
  }
  wait()
  return () => clearTimeout(timer)
}

const thisMinute = () => minuteOf(Date.now())

/** The page as it is built has no time: it is built once and read for as long as it is there. */
const noTime = () => 0

/**
 * The current time, to the minute. What goes by it, such as "the last hour", moves on once a
 * minute and is the same in between, so that it does not ask the API anew with every look.
 *
 * The time is read as an outside store: reading the clock while a component renders would
 * give two answers to one question.
 */
export function useMinute(): number {
  return useSyncExternalStore(subscribe, thisMinute, noTime)
}
