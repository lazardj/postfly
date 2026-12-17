/**
 * The pages before the sign-in: the sign-in itself and the setup. They have no sidebar, and
 * each says for itself who may stay on it.
 */
export default function AuthLayout({ children }: Readonly<{ children: React.ReactNode }>) {
  return (
    <div className="flex min-h-svh w-full items-center justify-center p-6 md:p-10">
      <div className="w-full max-w-sm">{children}</div>
    </div>
  )
}
