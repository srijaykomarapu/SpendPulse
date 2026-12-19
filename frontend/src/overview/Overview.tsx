import { ArrowDownToLine, ArrowRight, CalendarDays, CircleAlert, CreditCard, Gauge, TrendingUp, Wallet } from 'lucide-react'
import { useState } from 'react'
import { Link } from 'react-router-dom'
import {
  Bar, CartesianGrid, ComposedChart, Legend, Line, LineChart, ResponsiveContainer, Tooltip, XAxis, YAxis,
} from 'recharts'
import { MonthSelect } from '../components/MonthSelect'
import { useResource } from '../data/api'
import { compactRupees, displayDate, rupees, todayInIndia } from '../data/format'

type ParetoCategory = { category: string; amount: number; sharePercent: number; cumulativePercent: number }
type Report = {
  month: string
  dataThrough: string
  inProgress: boolean
  monthlySpend: number
  monthlyIncome: number
  incomeToExpenseRatio: number | null
  safeToSpend: number | null
  projectedSpend: number
  topMerchants: { merchant: string; amount: number; transactions: number }[]
  pareto: ParetoCategory[]
  categoryDrift: {
    category: string; current: number; previous: number; amountChange: number; sharePointChange: number
  }[]
  burnRate: { day: number; actual: number | null; projected: number | null }[]
  anomalies: {
    total: number
    alerts: { id: string; date: string; merchant: string; amount: number; dimension: string; label: string
      days: number; observations: number; average: number; zScore: number }[]
  }
  monthlySubscriptionCost: number | null
}

const tooltipStyle = { background: 'var(--surface)', borderColor: 'var(--border)', borderRadius: 8 }
const axis = { fill: 'var(--muted)', fontSize: 11 }

function paretoPlot(categories: ParetoCategory[]) {
  if (categories.length <= 8) return categories
  const leading = categories.slice(0, 8)
  return [...leading, {
    category: 'Remaining categories',
    amount: categories.slice(8).reduce((total, entry) => total + entry.amount, 0),
    sharePercent: 100 - leading[7].cumulativePercent,
    cumulativePercent: 100,
  }]
}

export function Overview() {
  const currentMonth = todayInIndia().slice(0, 7)
  const [month, setMonth] = useState(currentMonth)
  const resource = useResource<Report>(`/api/analytics/monthly?month=${encodeURIComponent(month)}`)
  const report = resource.status === 'ready' ? resource.data : null

  return (
    <>
      <div className="page-heading">
        <div><span className="eyebrow">SPENDING SNAPSHOT</span><h1 className="page-title">Overview</h1>
          <p className="muted">Track where your money goes and how fast you’re spending it.</p></div>
        <div className="panel month-bar">
          <span className="capture-title month-bar-label"><span className="metric-icon"><CalendarDays size={17} /></span>Reporting month</span>
          <MonthSelect value={month} maxMonth={currentMonth} onChange={setMonth} />
          {report && (
            <span className={`confidence ${report.inProgress ? 'high' : 'medium'}`}>
              {report.inProgress ? 'Current month' : 'Completed'}
            </span>
          )}
        </div>
      </div>
      {resource.status === 'loading' && <p className="panel section-panel" role="status">Loading monthly spending…</p>}
      {resource.status === 'error' && <p className="panel section-panel form-error" role="alert">{resource.message}</p>}
      {report && <MonthlyReport report={report} />}
    </>
  )
}

function MonthlyReport({ report }: { report: Report }) {
  const cards = [
    { title: 'Monthly Spend', amount: rupees(report.monthlySpend), icon: Wallet },
    { title: 'Monthly Income', amount: rupees(report.monthlyIncome), icon: ArrowDownToLine },
    { title: 'Daily Safe-to-Spend', amount: report.safeToSpend === null ? '—' : rupees(report.safeToSpend), icon: Gauge },
    { title: 'Income-to-Expense Ratio', amount: report.incomeToExpenseRatio === null ? '—' : `${report.incomeToExpenseRatio.toFixed(2)}×`, icon: TrendingUp },
    { title: 'Active Subscriptions Cost', amount: report.monthlySubscriptionCost === null ? '—' : rupees(report.monthlySubscriptionCost), icon: CreditCard },
    { title: 'Flagged Anomalies', amount: String(report.anomalies.total), icon: CircleAlert },
  ]
  return (
    <>
      <div className="metric-grid monthly-metrics">
        {cards.map(({ title, amount, icon: Icon }) => (
          <section className="panel metric" key={title}>
            <span className="metric-icon"><Icon size={18} /></span>
            <h2>{title}</h2><p>{amount}</p>
          </section>
        ))}
      </div>
      <p className="small muted">
        Data through {displayDate(report.dataThrough)} (IST).
        {report.inProgress && ' Safe-to-Spend divides unspent recorded income by the days left, including today.'}
      </p>
      <section className="panel section-panel">
        <h2>Unusual spending</h2>
        <p className="small muted">Flags expenses at least 3 standard deviations above the prior 30- or 90-day merchant or category average. Each comparison needs at least five earlier payments and some variation in their amounts.</p>
        {report.anomalies.alerts.length === 0
          ? <p className="small muted capture-tip">No unusual expenses flagged in this period.</p>
          : <div className="table-scroll">
            <table className="data-table">
              <thead><tr><th>Date</th><th>Merchant</th><th>Amount</th><th>Strongest signal</th><th>Prior average</th><th>Z-score</th></tr></thead>
              <tbody>{report.anomalies.alerts.map((alert) => (
                <tr key={alert.id}><td>{displayDate(alert.date)}</td><th scope="row">{alert.merchant}</th>
                  <td className="money">{rupees(alert.amount)}</td>
                  <td>{alert.dimension}: {alert.label} <small className="muted">({alert.days}d, {alert.observations} payments)</small></td>
                  <td className="money">{rupees(alert.average)}</td><td>{alert.zScore.toFixed(2)}</td></tr>
              ))}</tbody>
            </table>
            {report.anomalies.total > report.anomalies.alerts.length && <p className="small muted capture-tip">
              Showing {report.anomalies.alerts.length} of {report.anomalies.total} flagged expenses.
            </p>}
          </div>}
      </section>
      {report.monthlySpend === 0 && (
        <p className="panel section-panel muted">
          No expenses in this period. <Link className="text-link" to="/transactions">Go to transactions <ArrowRight size={15} /></Link>
        </p>
      )}
      {report.monthlySpend > 0 && (
        <>
          <div className="insight-grid">
            <section className="panel section-panel">
              <h2>Category Pareto</h2><p className="small muted">Spending by category and cumulative share.</p>
              <div className="chart-frame">
                <ResponsiveContainer width="100%" height="100%">
                  <ComposedChart data={paretoPlot(report.pareto)} margin={{ left: 0, right: 0, top: 14 }}>
                    <CartesianGrid stroke="var(--border)" vertical={false} />
                    <XAxis dataKey="category" tick={axis} tickFormatter={(value: string) => value.length > 13 ? `${value.slice(0, 11)}…` : value} />
                    <YAxis yAxisId="money" width={60} tick={axis} tickFormatter={compactRupees} />
                    <YAxis yAxisId="share" orientation="right" domain={[0, 100]} width={35}
                      tick={axis} tickFormatter={(value: number) => `${value}%`} />
                    <Tooltip contentStyle={tooltipStyle} itemStyle={{ color: 'var(--ink)' }}
                      formatter={(value, name) => name === 'Spend' ? rupees(Number(value)) : `${value}%`} />
                    <Legend />
                    <Bar yAxisId="money" dataKey="amount" name="Spend" fill="var(--accent)" radius={[4, 4, 0, 0]} />
                    <Line yAxisId="share" dataKey="cumulativePercent" name="Cumulative share" stroke="var(--chart-line)" strokeWidth={2} />
                  </ComposedChart>
                </ResponsiveContainer>
              </div>
            </section>
            <section className="panel section-panel">
              <h2>Top 5 Merchants</h2><p className="small muted">Ranked by total expenses.</p>
              <ol className="merchant-list">
                {report.topMerchants.map((item, index) => (
                  <li key={`${item.merchant}-${index}`}>
                    <span className="rank">{index + 1}</span>
                    <span className="merchant-name">{item.merchant}<small>{item.transactions} {item.transactions === 1 ? 'payment' : 'payments'}</small></span>
                    <strong className="money">{rupees(item.amount)}</strong>
                  </li>
                ))}
              </ol>
            </section>
          </div>
          <section className="panel section-panel">
            <div className="section-heading">
              <div><h2>Burn-Rate {report.inProgress ? 'Projection' : 'History'}</h2>
                <p className="small muted">{report.inProgress ? 'Forecast from average daily spend so far.' : 'Cumulative spending for the completed month.'}</p></div>
              <strong className="money">{rupees(report.projectedSpend)}</strong>
            </div>
            <div className="chart-frame">
              <ResponsiveContainer width="100%" height="100%">
                <LineChart data={report.burnRate} margin={{ right: 14, top: 12 }}>
                  <CartesianGrid stroke="var(--border)" vertical={false} />
                  <XAxis dataKey="day" tick={axis} />
                  <YAxis width={60} tick={axis} tickFormatter={compactRupees} />
                  <Tooltip contentStyle={tooltipStyle} itemStyle={{ color: 'var(--ink)' }}
                    labelFormatter={(value) => `Day ${value}`} formatter={(value) => rupees(Number(value))} />
                  <Legend />
                  <Line dataKey="actual" name="Actual spend" dot={false} strokeWidth={2.5} stroke="var(--accent)" />
                  {report.inProgress && <Line dataKey="projected" name="Projected spend" dot={false}
                    strokeWidth={2.5} strokeDasharray="5 4" stroke="var(--chart-line)" />}
                </LineChart>
              </ResponsiveContainer>
            </div>
          </section>
        </>
      )}
      {report.categoryDrift.length > 0 && (
        <section className="panel section-panel">
          <h2>Month-over-Month Category Drift</h2>
          <p className="small muted">{report.inProgress ? 'Month to date compared with the full previous month.' : 'Compared with the previous calendar month.'}</p>
          <div className="table-scroll">
            <table className="data-table"><thead>
              <tr><th>Category</th><th>This month</th><th>Previous month</th><th>Spend change</th><th>Share change</th></tr>
            </thead><tbody>
              {report.categoryDrift.map((category) => (
                <tr key={category.category}><th scope="row">{category.category}</th>
                  <td className="money">{rupees(category.current)}</td><td className="money">{rupees(category.previous)}</td>
                  <td className="money">{category.amountChange > 0 ? '+' : ''}{rupees(category.amountChange)}</td>
                  <td>{category.sharePointChange > 0 ? '+' : ''}{category.sharePointChange.toFixed(2)} pp</td></tr>
              ))}
            </tbody></table>
          </div>
        </section>
      )}
    </>
  )
}
