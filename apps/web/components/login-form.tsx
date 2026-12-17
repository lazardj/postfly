"use client"

import { useQueryClient } from "@tanstack/react-query"
import { Loader2Icon } from "lucide-react"
import { useEffect, useRef, useState } from "react"

import { Button } from "@workspace/ui/components/button"
import {
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
} from "@workspace/ui/components/card"
import {
  Field,
  FieldDescription,
  FieldError,
  FieldGroup,
  FieldLabel,
} from "@workspace/ui/components/field"
import { Input } from "@workspace/ui/components/input"

import { Logo } from "@/components/logo"
import { NoAnswer } from "@/components/no-answer"
import { useSession } from "@/hooks/use-session"
import { apiProblem, fieldOf, messageOf } from "@/lib/api/errors"
import { $api, SESSION_KEY } from "@/lib/api/query"
import { HOME_PATH, safeNext, setupRedirect, signInRedirect } from "@/lib/auth/guard"

/** What the address of this page names as the place to go to after the sign-in. */
const nextInAddress = () => new URLSearchParams(window.location.search).get("next")

/** What a form of this file has typed into one of its fields. */
const typed = (form: FormData, field: string) => String(form.get(field) ?? "")

/** The logo, and below it a card with a title, a line about it and a form. */
function AuthCard({
  title,
  description,
  children,
}: {
  title: string
  description: string
  children: React.ReactNode
}) {
  return (
    <div className="flex flex-col gap-6">
      <div className="flex justify-center">
        <Logo className="h-8" />
      </div>
      <Card>
        <CardHeader>
          <CardTitle>
            <h1>{title}</h1>
          </CardTitle>
          <CardDescription>{description}</CardDescription>
        </CardHeader>
        <CardContent>{children}</CardContent>
      </Card>
    </div>
  )
}

/** The button that sends a form. It turns while the answer is on its way. */
function Submit({ busy, disabled, children }: React.ComponentProps<"button"> & { busy: boolean }) {
  return (
    <Button type="submit" disabled={disabled || busy}>
      {busy ? <Loader2Icon aria-hidden="true" className="animate-spin" /> : null}
      {children}
    </Button>
  )
}

/**
 * The sign-in page: an email address, a password and a button.
 *
 * A sign-in that fails shows the words of the API, which do not say whether the address or the
 * password was wrong. One that works leads to the page that the visitor was sent away from, if
 * the address names one of this app (`safeNext`), and to the events otherwise.
 */
export function LoginForm() {
  const session = useSession()
  const answer = session.data
  const password = useRef<HTMLInputElement>(null)
  const login = $api.useMutation("post", "/api/auth/login", {
    // A whole new page: it asks who is signed in, and starts with nothing in memory.
    onSuccess: () => window.location.assign(safeNext(nextInAddress())),
    // Ready for the next try: what is typed now replaces the password that was wrong.
    onError: () => password.current?.select(),
  })

  useEffect(() => {
    const elsewhere = answer ? signInRedirect(answer, nextInAddress()) : null
    if (elsewhere) {
      window.location.replace(elsewhere)
    }
  }, [answer])

  // Whoever is signed in, and everybody while there is no admin, is on the way elsewhere. And
  // until the answer is there, the browser has no CSRF token to send with the sign-in.
  const stays = answer !== undefined && signInRedirect(answer, null) === null

  return (
    <AuthCard
      title="Log in to Postfly"
      description="Enter the email address and the password of the admin."
    >
      {session.isError && !answer ? (
        <NoAnswer error={session.error} onRetry={() => void session.refetch()} />
      ) : (
        <form
          onSubmit={(event) => {
            event.preventDefault()
            const form = new FormData(event.currentTarget)
            login.mutate({
              body: { email: typed(form, "email"), password: typed(form, "password") },
            })
          }}
        >
          <FieldGroup>
            <Field>
              <FieldLabel htmlFor="email">Email</FieldLabel>
              <Input id="email" name="email" type="email" autoComplete="username" required />
            </Field>
            <Field>
              <FieldLabel htmlFor="password">Password</FieldLabel>
              <Input
                ref={password}
                id="password"
                name="password"
                type="password"
                autoComplete="current-password"
                required
              />
            </Field>
            {login.isError ? <FieldError>{messageOf(login.error)}</FieldError> : null}
            <Field>
              <Submit disabled={!stays} busy={login.isPending || login.isSuccess}>
                Login
              </Submit>
            </Field>
          </FieldGroup>
        </form>
      )}
    </AuthCard>
  )
}

const MISMATCH = "The two passwords are not the same."

/**
 * The setup page: it creates the admin account of an instance that has none, and signs in.
 *
 * What an address and a password must be like is the API's to say. Its words are shown at the
 * field that they are about. The one thing the page checks itself is that the password was
 * typed the same twice, because the API gets it once.
 */
export function SetupForm() {
  const queryClient = useQueryClient()
  const session = useSession()
  const answer = session.data
  const fields = useRef<HTMLFormElement>(null)
  const [mismatch, setMismatch] = useState(false)
  /** Puts the cursor into a field, with what is in it marked, ready to be typed over. */
  const select = (field: string | undefined) => {
    const input = fields.current?.elements.namedItem(field ?? "")
    if (input instanceof HTMLInputElement) {
      input.select()
    }
  }
  const setup = $api.useMutation("post", "/api/auth/setup", {
    // A whole new page, as after a sign-in.
    onSuccess: () => window.location.assign(HOME_PATH),
    onError: (error) => {
      select(fieldOf(error))
      if (apiProblem(error)?.code === "setup_done") {
        // Somebody else was first. The answer to who is signed in now leads to the sign-in.
        void queryClient.invalidateQueries({ queryKey: SESSION_KEY })
      }
    },
  })

  useEffect(() => {
    const elsewhere = answer ? setupRedirect(answer) : null
    if (elsewhere) {
      window.location.replace(elsewhere)
    }
  }, [answer])

  const stays = answer !== undefined && setupRedirect(answer) === null
  const refused = setup.isError && !mismatch ? fieldOf(setup.error) : undefined
  const message = setup.isError && !mismatch ? messageOf(setup.error) : undefined
  const about = (field: string) => (refused === field ? message : undefined)

  return (
    <AuthCard
      title="Create the admin account"
      description="This instance has no admin yet. Whoever creates the account is the admin."
    >
      {session.isError && !answer ? (
        <NoAnswer error={session.error} onRetry={() => void session.refetch()} />
      ) : (
        <form
          ref={fields}
          onSubmit={(event) => {
            event.preventDefault()
            const form = new FormData(event.currentTarget)
            const differ = typed(form, "password") !== typed(form, "confirm")
            setMismatch(differ)
            if (differ) {
              select("confirm")
              return
            }
            setup.mutate({
              body: { email: typed(form, "email"), password: typed(form, "password") },
            })
          }}
        >
          <FieldGroup>
            <Field data-invalid={about("email") ? true : undefined}>
              <FieldLabel htmlFor="email">Email</FieldLabel>
              <Input
                id="email"
                name="email"
                type="email"
                autoComplete="username"
                required
                aria-invalid={about("email") ? true : undefined}
                aria-describedby="email-error"
              />
              <FieldError id="email-error">{about("email")}</FieldError>
            </Field>
            <Field data-invalid={about("password") ? true : undefined}>
              <FieldLabel htmlFor="password">Password</FieldLabel>
              <Input
                id="password"
                name="password"
                type="password"
                autoComplete="new-password"
                required
                aria-invalid={about("password") ? true : undefined}
                aria-describedby="password-hint password-error"
              />
              <FieldDescription id="password-hint">12 to 128 characters.</FieldDescription>
              <FieldError id="password-error">{about("password")}</FieldError>
            </Field>
            <Field data-invalid={mismatch ? true : undefined}>
              <FieldLabel htmlFor="confirm">Confirm password</FieldLabel>
              <Input
                id="confirm"
                name="confirm"
                type="password"
                autoComplete="new-password"
                required
                aria-invalid={mismatch ? true : undefined}
                aria-describedby="confirm-error"
              />
              <FieldError id="confirm-error">{mismatch ? MISMATCH : undefined}</FieldError>
            </Field>
            {message && !refused ? <FieldError>{message}</FieldError> : null}
            <Field>
              <Submit disabled={!stays} busy={setup.isPending || setup.isSuccess}>
                Create account
              </Submit>
            </Field>
          </FieldGroup>
        </form>
      )}
    </AuthCard>
  )
}
