import { createContext, useCallback, useContext, useEffect, useRef, useState, type ReactNode } from 'react'

type Session = {
  user: { id: string; email: string }
  accessToken: string
  expiresIn: number
}

type Credentials = { email: string; password: string }

type SessionContextValue = {
  session: Session | null
  authenticate: (mode: 'login' | 'signup', credentials: Credentials) => Promise<void>
  signOut: () => Promise<void>
  apiFetch: (path: string, options?: RequestInit) => Promise<Response>
}

const SessionContext = createContext<SessionContextValue | null>(null)
const sessionHeaders = { 'X-SpendPulse-Session': '1' }

async function restoreSession(): Promise<Session | null> {
  const response = await fetch('/api/auth/refresh', { method: 'POST', headers: sessionHeaders })
  if (response.status === 401) return null
  if (!response.ok) throw new Error('Could not restore your session.')
  return response.json()
}

let sessionRestore: Promise<Session | null> | undefined

function restoreOnce() {
  // Share the request across effect re-runs so a refresh token is only used once.
  sessionRestore ??= restoreSession().finally(() => { sessionRestore = undefined })
  return sessionRestore
}

export function SessionProvider({ children }: { children: ReactNode }) {
  const [session, setSession] = useState<Session | null>(null)
  const latest = useRef<Session | null>(null)
  const signingOut = useRef(false)
  const [status, setStatus] = useState<'loading' | 'ready' | 'error'>('loading')
  const [attempt, setAttempt] = useState(0)

  const updateSession = useCallback((value: Session | null) => {
    latest.current = value
    setSession(value)
  }, [])

  useEffect(() => {
    let active = true
    restoreOnce().then(
      (restored) => {
        if (!active) return
        updateSession(restored)
        setStatus('ready')
      },
      () => { if (active) setStatus('error') },
    )
    return () => { active = false }
  }, [attempt, updateSession])

  const apiFetch = useCallback(async (path: string, options: RequestInit = {}) => {
    const starting = latest.current
    if (!starting || signingOut.current) throw new Error('Sign in to continue.')
    const send = (accessToken: string) => {
      const headers = new Headers(options.headers)
      headers.set('Authorization', `Bearer ${accessToken}`)
      return fetch(path, { ...options, headers })
    }
    const response = await send(starting.accessToken)
    if (response.status !== 401) return response
    options.signal?.throwIfAborted()
    let current = latest.current
    if (signingOut.current || current?.user.id !== starting.user.id) return response
    if (current.accessToken === starting.accessToken) {
      current = await restoreOnce()
      if (signingOut.current || latest.current?.user.id !== starting.user.id) return response
      if (current?.user.id !== starting.user.id) {
        updateSession(null)
        return response
      }
      updateSession(current)
    }
    return send(current.accessToken)
  }, [updateSession])

  async function authenticate(mode: 'login' | 'signup', credentials: Credentials) {
    const response = await fetch(`/api/auth/${mode}`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(credentials),
    })
    if (response.status === 401) throw new Error('Invalid email or password.')
    if (response.status === 409) throw new Error('An account already uses this email.')
    if (response.status === 400) throw new Error('Check your email and password and try again.')
    if (!response.ok) throw new Error('SpendPulse could not connect. Try again.')
    updateSession(await response.json())
  }

  async function signOut() {
    signingOut.current = true
    try {
      await sessionRestore?.catch(() => undefined)
      const response = await fetch('/api/auth/logout', { method: 'POST', headers: sessionHeaders })
      if (!response.ok) throw new Error('Could not sign out. Try again.')
      updateSession(null)
    } finally {
      signingOut.current = false
    }
  }

  if (status === 'loading') {
    return <main className="status-page" role="status">Opening SpendPulse…</main>
  }
  if (status === 'error') {
    return (
      <main className="status-page">
        <p role="alert">Could not restore your session.</p>
        <button className="primary-button" onClick={() => {
          setStatus('loading')
          setAttempt((previous) => previous + 1)
        }}>Try again</button>
      </main>
    )
  }
  return <SessionContext.Provider value={{ session, authenticate, signOut, apiFetch }}>{children}</SessionContext.Provider>
}

export function useSession() {
  const context = useContext(SessionContext)
  if (!context) throw new Error('useSession requires SessionProvider')
  return context
}
