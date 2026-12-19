import { AlertTriangle, CalendarClock, CreditCard, RefreshCw, ShoppingBasket, TrendingUp } from 'lucide-react'
import { useState } from 'react'
import { useSession } from '../auth/session'
import { readJson, useResource } from '../data/api'
import { displayDate, rupees } from '../data/format'

type Plan = {
  id: string
  merchant: string
  kind: 'FIXED' | 'HABITUAL'
  cadence: string
  intervalDays: number
  lastPaymentDate: string
  lastPaymentAmount: number
  projectedAmount: number
  nextRenewalDate: string
  annualizedCost: number
  observedPayments: number | null
  previousPrice: number | null
  priceHikeDate: string | null
}

type Report = {
  asOf: string
  upcomingThrough: string
  analyzedAt: string | null
  monthlyFixedCost: number
  upcomingTotal: number
  fixed: Plan[]
  habitual: Plan[]
  upcoming: Plan[]
  priceHikes: Plan[]
}

function cadenceLabel(plan: Plan) {
  return `${plan.cadence.charAt(0) + plan.cadence.slice(1).toLowerCase()} · ${plan.intervalDays}d`
}

function PlanTable({ plans, empty }: { plans: Plan[]; empty: string }) {
  if (plans.length === 0) return <p className="small muted capture-tip">{empty}</p>
  return (
    <div className="table-scroll">
      <table className="data-table">
        <thead><tr><th>Merchant</th><th>Cadence</th><th>Last paid</th><th>Expected</th><th>Next renewal</th><th>Annualized</th><th>Payments seen</th></tr></thead>
        <tbody>{plans.map((plan) => (
          <tr key={plan.id}>
            <th scope="row">{plan.merchant}{plan.priceHikeDate && <small className="transaction-note"><AlertTriangle size={12} /> Price hike from {rupees(plan.previousPrice ?? 0)}</small>}</th>
            <td>{cadenceLabel(plan)}</td>
            <td>{displayDate(plan.lastPaymentDate)}<small className="transaction-note money">{rupees(plan.lastPaymentAmount)}</small></td>
            <td className="money bold">{rupees(plan.projectedAmount)}</td>
            <td>{displayDate(plan.nextRenewalDate)}</td>
            <td className="money">{rupees(plan.annualizedCost)}</td>
            <td>{plan.observedPayments ?? '—'}</td>
          </tr>
        ))}</tbody>
      </table>
    </div>
  )
}

export function SubscriptionsPage() {
  const { apiFetch } = useSession()
  const [revision, setRevision] = useState(0)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const status = useResource<Report>('/api/subscriptions', revision)
  const report = status.status === 'ready' ? status.data : null

  async function refresh() {
    setBusy(true)
    setError('')
    try {
      await readJson(await apiFetch('/api/subscriptions/refresh?force=true', { method: 'POST' }))
      setRevision((previous) => previous + 1)
    } catch (failure) {
      setError(failure instanceof Error ? failure.message : 'Could not refresh subscriptions.')
    } finally {
      setBusy(false)
    }
  }

  return (
    <>
      <div className="page-heading">
        <div><span className="eyebrow">RECURRING SPENDING</span><h1 className="page-title">Subscriptions &amp; Refills</h1>
          <p className="muted">Automatic detection from your expense history. Refresh after importing new statements.</p></div>
        <button className="primary-button" onClick={refresh} disabled={busy}><RefreshCw size={17} /> {busy ? 'Scanning…' : 'Refresh detection'}</button>
      </div>
      {status.status === 'loading' && <p role="status" className="panel section-panel">Loading recurring payments…</p>}
      {status.status === 'error' && <p role="alert" className="panel section-panel form-error">{status.message}</p>}
      {error && <p role="alert" className="panel section-panel form-error">{error}</p>}
      {report && (
        <>
          <div className="metric-grid">
            <section className="panel metric"><span className="metric-icon"><CreditCard size={18} /></span><h2>Monthly fixed cost</h2><p>{rupees(report.monthlyFixedCost)}</p></section>
            <section className="panel metric"><span className="metric-icon"><CalendarClock size={18} /></span><h2>Next 7 days</h2><p>{rupees(report.upcomingTotal)}</p></section>
            <section className="panel metric"><span className="metric-icon"><TrendingUp size={18} /></span><h2>Price hikes</h2><p>{report.priceHikes.length}</p></section>
            <section className="panel metric"><span className="metric-icon"><ShoppingBasket size={18} /></span><h2>Refills tracked</h2><p>{report.habitual.length}</p></section>
          </div>

          {report.priceHikes.length > 0 && (
            <section className="panel section-panel hike-panel">
              <h2 className="capture-title"><AlertTriangle size={18} /> Price-hike alerts</h2>
              <ul className="hike-list">
                {report.priceHikes.map((plan) => (
                  <li key={plan.id}><span><strong>{plan.merchant}</strong> rose from {rupees(plan.previousPrice ?? 0)} to {rupees(plan.projectedAmount)} on {displayDate(plan.priceHikeDate ?? plan.lastPaymentDate)}</span><span className="money">+{rupees(plan.projectedAmount - (plan.previousPrice ?? 0))} / payment</span></li>
                ))}
              </ul>
            </section>
          )}

          <section className="panel section-panel">
            <h2>Upcoming debits · next 7 days</h2>
            <p className="small muted">Through {displayDate(report.upcomingThrough)} (Asia/Kolkata). Expected amounts use the latest stable price for fixed plans and the recent average for refills.</p>
            <PlanTable plans={report.upcoming} empty="No renewals expected in the next 7 days." />
          </section>

          <section className="panel section-panel">
            <h2>Fixed subscriptions</h2>
            <p className="small muted">Amounts stay within 5% of their stable price, allowing for a price-tier change. Monthly, quarterly and annual cycles are detected from payment gaps.</p>
            <PlanTable plans={report.fixed} empty="No fixed subscriptions detected yet. Weekly, monthly and quarterly plans need at least three similarly spaced payments; annual plans need at least two." />
          </section>

          <section className="panel section-panel">
            <h2>Habitual refills</h2>
            <p className="small muted">Groceries, pharmacy and other repeat purchases whose amounts vary, but whose timing is regular.</p>
            <PlanTable plans={report.habitual} empty="No habitual refills detected yet." />
          </section>

          <p className="small muted">
            {report.analyzedAt ? `Last scanned ${new Date(report.analyzedAt).toLocaleString('en-IN', { timeZone: 'Asia/Kolkata' })} (IST). ` : 'Not scanned yet. '}
            Detection groups payments by normalized merchant, so statements that use the same merchant name work best.
          </p>
        </>
      )}
    </>
  )
}
