import { Activity, ArrowRight, LockKeyhole, Mail, ScanLine, ShieldCheck } from 'lucide-react'
import { useState, type FormEvent } from 'react'
import { Link, Navigate } from 'react-router-dom'
import { useSession } from './auth/session'

export function Brand() {
  return <span className="brand"><span className="brand-icon"><Activity size={19} /></span>SpendPulse</span>
}

export function AuthPage({ mode }: { mode: 'login' | 'signup' }) {
  const { session, authenticate } = useSession()
  const [email, setEmail] = useState('')
  const [password, setPassword] = useState('')
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)
  const isSignup = mode === 'signup'

  if (session) return <Navigate to="/" replace />

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    setError('')
    if (new TextEncoder().encode(password).length > 72) {
      setError('Use a password of at most 72 UTF-8 bytes.')
      return
    }
    if (password.trim().length === 0) {
      setError('Enter a password.')
      return
    }
    setBusy(true)
    try {
      await authenticate(mode, { email: email.trim(), password })
    } catch (failure) {
      setError(failure instanceof TypeError ? 'Unable to connect. Try again.' : (failure as Error).message)
    } finally {
      setBusy(false)
    }
  }

  return (
    <main className="auth-layout">
      <aside className="auth-story">
        <Brand />
        <div className="auth-story-content">
          <span className="eyebrow">PERSONAL FINANCE WORKSPACE</span>
          <h2>See where your<br />money goes.</h2>
          <p>A dedicated workspace for your spending, paper bills, and recurring payments.</p>
          <div className="story-tile"><ScanLine size={19} /><span>Receipts, spending &amp; subscriptions</span></div>
        </div>
        <span className="story-footer"><ShieldCheck size={16} /> Private by account</span>
      </aside>
      <section className="auth-main" aria-labelledby="auth-title">
        <div className="auth-form-card">
          <div className="mobile-brand"><Brand /></div>
          <span className="eyebrow">{isSignup ? 'GET STARTED' : 'YOUR WORKSPACE'}</span>
          <h1 id="auth-title">{isSignup ? 'Create your account' : 'Welcome back'}</h1>
          <p className="muted">{isSignup ? 'Set up your personal SpendPulse workspace.' : 'Sign in to your SpendPulse account.'}</p>
          <form className="auth-form" onSubmit={submit}>
            <label htmlFor="email">Email address</label>
            <div className="field">
              <Mail size={17} aria-hidden="true" />
              <input id="email" type="email" autoComplete="email" maxLength={254} placeholder="you@example.com"
                required value={email} onChange={(event) => setEmail(event.target.value)} />
            </div>
            <label htmlFor="password">Password</label>
            <div className="field">
              <LockKeyhole size={17} aria-hidden="true" />
              <input id="password" type="password" autoComplete={isSignup ? 'new-password' : 'current-password'}
                minLength={isSignup ? 8 : undefined} maxLength={72} required value={password}
                onChange={(event) => setPassword(event.target.value)}
                aria-describedby={isSignup ? 'password-hint' : undefined} />
            </div>
            {isSignup && <p className="field-hint" id="password-hint">Use at least 8 characters.</p>}
            {error && <p className="form-error" role="alert">{error}</p>}
            <button className="primary-button" disabled={busy}>
              {busy ? 'Please wait…' : isSignup ? 'Create account' : 'Sign in'} <ArrowRight size={17} />
            </button>
          </form>
          <p className="auth-switch">
            {isSignup ? 'Already have an account? ' : 'New to SpendPulse? '}
            <Link to={isSignup ? '/login' : '/signup'}>{isSignup ? 'Sign in' : 'Create an account'}</Link>
          </p>
        </div>
      </section>
    </main>
  )
}
