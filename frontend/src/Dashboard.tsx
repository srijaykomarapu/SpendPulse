import {
  Activity, ChartNoAxesCombined, ChartPie, CreditCard, Inbox, LayoutDashboard, List, LogOut, Menu, Moon, ScanLine, Sun,
} from 'lucide-react'
import { useEffect, useState } from 'react'
import { Link, Navigate, NavLink, Outlet, useLocation } from 'react-router-dom'
import { Brand } from './AuthPage'
import { useSession } from './auth/session'

export const navigation = [
  { to: '/', label: 'Overview', icon: LayoutDashboard },
  { to: '/scan', label: 'Scan from Camera', icon: ScanLine },
  { to: '/inbox', label: 'Smart Capture Inbox', icon: Inbox },
  { to: '/transactions', label: 'Transactions', icon: List },
  { to: '/analysis', label: 'Analysis Wing', icon: ChartNoAxesCombined },
  { to: '/wheel', label: 'Spend Wheel', icon: ChartPie },
  { to: '/subscriptions', label: 'Subscriptions & Refills', icon: CreditCard },
  { to: '/insights', label: 'Insights & Model Health', icon: Activity },
]

export function DashboardLayout() {
  const { session, signOut } = useSession()
  const location = useLocation()
  const [dark, setDark] = useState(() => {
    const saved = localStorage.getItem('spendpulse-theme')
    return saved ? saved === 'dark' : true
  })
  const [signingOut, setSigningOut] = useState(false)
  const [logoutError, setLogoutError] = useState('')
  const [sidebarCollapsed, setSidebarCollapsed] = useState(
    () => localStorage.getItem('spendpulse-sidebar') === 'collapsed',
  )

  function toggleSidebar() {
    setSidebarCollapsed((current) => {
      const next = !current
      localStorage.setItem('spendpulse-sidebar', next ? 'collapsed' : 'open')
      return next
    })
  }

  useEffect(() => {
    document.documentElement.dataset.theme = dark ? 'dark' : 'light'
    localStorage.setItem('spendpulse-theme', dark ? 'dark' : 'light')
  }, [dark])

  if (!session) return <Navigate to="/login" replace />

  async function logout() {
    setSigningOut(true)
    setLogoutError('')
    try {
      await signOut()
    } catch {
      setLogoutError('Could not sign out. Try again.')
    } finally {
      setSigningOut(false)
    }
  }

  const page = navigation.find((item) => item.to === location.pathname)
  return (
    <div className={`dashboard-layout ${sidebarCollapsed ? 'sidebar-collapsed' : ''}`}>
      <aside className="sidebar" aria-hidden={sidebarCollapsed} inert={sidebarCollapsed}>
        <div className="sidebar-inner">
          <Link to="/" aria-label="SpendPulse overview"><Brand /></Link>
          <nav className="sidebar-nav" aria-label="Workspace">
            <span className="eyebrow nav-caption">WORKSPACE</span>
            {navigation.map(({ to, label, icon: Icon }) => (
              <NavLink end key={to} to={to}><Icon size={18} aria-hidden="true" />{label}</NavLink>
            ))}
          </nav>
          <div className="sidebar-footer">
            <span className="avatar" aria-hidden="true">{session.user.email[0].toUpperCase()}</span>
            <span className="account-email" title={session.user.email}>{session.user.email}</span>
          </div>
        </div>
      </aside>
      <div className="min-w-0">
        <header className="topbar">
          <div className="flex items-center gap-2">
            <button type="button" className="icon-button sidebar-toggle" aria-label="Toggle sidebar"
              aria-expanded={!sidebarCollapsed} title="Toggle sidebar" onClick={toggleSidebar}>
              <Menu size={18} />
            </button>
            <span>Workspace <span className="muted">/</span> <strong>{page?.label}</strong></span>
          </div>
          <div className="flex items-center gap-2">
            <button className="icon-button" onClick={() => setDark(!dark)}
              aria-label={dark ? 'Switch to light mode' : 'Switch to dark mode'}>
              {dark ? <Sun size={17} /> : <Moon size={17} />}
            </button>
            <button className="secondary-button" disabled={signingOut} onClick={logout}>
              <LogOut size={16} /> {signingOut ? 'Signing out…' : 'Sign out'}
            </button>
          </div>
        </header>
        <main className="workspace">
          {logoutError && <p className="form-error" role="alert">{logoutError}</p>}
          <Outlet />
        </main>
      </div>
      <nav className="mobile-bottom-nav" aria-label="Quick navigation">
        {navigation.filter((item) => ['/', '/scan', '/wheel', '/transactions'].includes(item.to)).map(({ to, label, icon: Icon }) => (
          <NavLink end key={to} to={to} aria-label={label}>
            <Icon size={20} aria-hidden="true" />
            <span>{to === '/' ? 'Overview' : to === '/scan' ? 'Scan' : to === '/wheel' ? 'Wheel' : 'Activity'}</span>
          </NavLink>
        ))}
      </nav>
    </div>
  )
}

export function WorkspacePlaceholder({ title, detail }: { title: string; detail: string }) {
  return (
    <>
      <span className="eyebrow">WORKSPACE</span>
      <h1 className="page-title">{title}</h1>
      <section className="panel empty-panel">
        <h2>Coming in a later phase</h2>
        <p className="muted">{detail}</p>
      </section>
    </>
  )
}
