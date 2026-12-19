import { lazy, StrictMode, Suspense } from 'react'
import { createRoot } from 'react-dom/client'
import { BrowserRouter, Navigate, Route, Routes } from 'react-router-dom'
import { AuthPage } from './AuthPage'
import { DashboardLayout, WorkspacePlaceholder } from './Dashboard'
import { SessionProvider } from './auth/session'
import { InboxPage } from './capture/InboxPage'
import { ScanPage } from './capture/ScanPage'
import { ModelHealth } from './model/ModelHealth'
import { SubscriptionsPage } from './subscriptions/SubscriptionsPage'
import { TransactionsPage } from './transactions/TransactionsPage'
import './styles.css'

const Overview = lazy(() => import('./overview/Overview').then((module) => ({ default: module.Overview })))
const AnalysisWing = lazy(() => import('./analysis/AnalysisWing').then((module) => ({ default: module.AnalysisWing })))
const SpendWheel = lazy(() => import('./analysis/SpendWheel').then((module) => ({ default: module.SpendWheel })))

const placeholders: { path: string; title: string; detail: string }[] = []

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <BrowserRouter>
      <SessionProvider>
        <Routes>
          <Route path="/login" element={<AuthPage key="login" mode="login" />} />
          <Route path="/signup" element={<AuthPage key="signup" mode="signup" />} />
          <Route element={<DashboardLayout />}>
            <Route index element={<Suspense fallback={<p role="status">Opening overview…</p>}><Overview /></Suspense>} />
            <Route path="transactions" element={<TransactionsPage />} />
            <Route path="analysis" element={<Suspense fallback={<p role="status">Opening Analysis Wing…</p>}><AnalysisWing /></Suspense>} />
            <Route path="wheel" element={<Suspense fallback={<p role="status">Opening Spend Wheel…</p>}><SpendWheel /></Suspense>} />
            <Route path="scan" element={<ScanPage />} />
            <Route path="inbox" element={<InboxPage />} />
            <Route path="insights" element={<ModelHealth />} />
            <Route path="subscriptions" element={<SubscriptionsPage />} />
            {placeholders.map(({ path, title, detail }) => (
              <Route key={path} path={path} element={<WorkspacePlaceholder title={title} detail={detail} />} />
            ))}
          </Route>
          <Route path="*" element={<Navigate to="/" replace />} />
        </Routes>
      </SessionProvider>
    </BrowserRouter>
  </StrictMode>,
)
