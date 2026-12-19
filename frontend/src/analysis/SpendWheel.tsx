import { CalendarDays, ChevronDown, ChevronRight, MousePointerClick } from 'lucide-react'
import { useEffect, useState } from 'react'
import { Cell, Pie, PieChart, ResponsiveContainer, Sector, Tooltip } from 'recharts'
import { MonthSelect } from '../components/MonthSelect'
import { useSession } from '../auth/session'
import { readJson, useResource } from '../data/api'
import { displayDate, rupees, todayInIndia } from '../data/format'

const PALETTE = ['#6d5df0', '#f59e0b', '#10b981', '#ef4444', '#3b82f6', '#ec4899',
  '#14b8a6', '#f97316', '#8b5cf6']

type CategorySummary = {
  category: string
  totalAmount: number
  transactionCount: number
  percentShare: number
  momDeltaPct: number | null
}

type WheelChild = { name: string; totalAmount: number }
type WheelCategory = { category: string; totalAmount: number; children: WheelChild[] }
type WheelResponse = { totalAmount: number; categories: WheelCategory[] }

type ItemDetail = { id: number; itemName: string; quantity: number | null; unitPrice: number | null; totalPrice: number }
type TxnDetail = {
  id: string; date: string; merchant: string; amount: number; note: string | null; items: ItemDetail[]
}
type CategoryDetail = {
  category: string
  totalAmount: number
  transactionCount: number
  momDeltaPct: number | null
  transactions: TxnDetail[]
  topMerchants: { merchant: string; totalAmount: number }[]
  biggestBill: { merchant: string; amount: number; date: string } | null
  anomalyCount: number
}

function bucketOf(raw: string): string {
  const value = raw.toLowerCase()
  if (value.includes('grocer')) return 'Groceries'
  if (value.includes('medplus') || value.includes('pharmac') || value.includes('medicine')
    || value.includes('health') || value.includes('medical')) return 'Medicine & Health'
  if (value.includes('subscription')) return 'Subscriptions'
  if (value.includes('transport') || value.includes('travel') || value.includes('fuel')) return 'Transport'
  if (value.includes('utilit') || value.includes('electric') || value.includes('household')
    || value.includes('rent') || value.includes('broadband') || value.includes('wifi')
    || value.includes('internet')) return 'Utilities'
  if (value.includes('food') || value.includes('dining') || value.includes('restaurant')
    || value.includes('cafe')) return 'Food & Dining'
  if (value.includes('entertainment') || value.includes('movie') || value.includes('gaming')
    || value.includes('culture')) return 'Entertainment'
  if (value.includes('shopping') || value.includes('apparel') || value.includes('beauty')
    || value.includes('retail')) return 'Shopping'
  return 'Other'
}

function isFiniteNumber(value: unknown): value is number {
  return typeof value === 'number' && Number.isFinite(value)
}

function safeMoney(value: unknown, prefix = ''): string {
  return isFiniteNumber(value) ? `${prefix}${rupees(value)}` : '—'
}

function safePct(value: unknown): string {
  return isFiniteNumber(value) ? `${value.toFixed(1)}%` : '—'
}

function MomPill({ value }: { value: number | null }) {
  if (value === null) return <span className="confidence medium">New</span>
  if (!isFiniteNumber(value)) return <span className="confidence medium">No comparison</span>
  const tone = value > 0 ? 'mom-up' : value < 0 ? 'mom-down' : ''
  return <span className={`confidence ${tone}`}>{value > 0 ? '+' : ''}{value.toFixed(1)}% MoM</span>
}

function renderActive(props: any) {
  return (
    <Sector {...props} outerRadius={(props.outerRadius ?? 0) + 8} cornerRadius={6}
      stroke="var(--surface)" strokeWidth={2} />
  )
}

function WheelTip({ active, payload, total }: { active?: boolean; payload?: any[]; total: number }) {
  if (!active || !payload?.length) return null
  const entry = payload[0].payload
  const isOuter = Boolean(entry.parent)
  const percentTotal = total > 0 ? (entry.value / total) * 100 : 0
  return (
    <div className="wheel-tooltip" role="status">
      <strong>{entry.name}</strong>
      {isOuter && <span className="small muted"> in {entry.parent}</span>}
      <div className="money">{safeMoney(entry.value)}</div>
      <div className="small muted">
        {safePct(percentTotal)} of month
        {isOuter && <> · {safePct(entry.percentOfCategory)} of {entry.parent}</>}
      </div>
      {!isOuter && <div className="capture-tip"><MomPill value={entry.momDeltaPct} /></div>}
    </div>
  )
}

export function SpendWheel() {
  const { apiFetch } = useSession()
  const currentMonth = todayInIndia().slice(0, 7)
  const [month, setMonth] = useState(currentMonth)
  const [selected, setSelected] = useState<string | null>(null)
  const [hoverInner, setHoverInner] = useState<string | null>(null)
  const [hoverOuter, setHoverOuter] = useState<string | null>(null)
  const [detail, setDetail] = useState<CategoryDetail | null>(null)
  const [detailError, setDetailError] = useState('')
  const [expanded, setExpanded] = useState<string[]>([])

  const summariesRes = useResource<CategorySummary[]>(`/api/analytics/categories?month=${encodeURIComponent(month)}`)
  const wheelRes = useResource<WheelResponse>(`/api/analytics/wheel?month=${encodeURIComponent(month)}`)
  const summaries = summariesRes.status === 'ready'
    ? summariesRes.data.filter((entry) => isFiniteNumber(entry.totalAmount)) : []
  const total = summaries.reduce((sum, entry) => sum + entry.totalAmount, 0)

  const innerData = summaries.filter((entry) => entry.totalAmount > 0)
    .map((entry) => ({ ...entry, name: entry.category, color: PALETTE[summaries.indexOf(entry) % PALETTE.length] }))

  const outerData = (() => {
    if (wheelRes.status !== 'ready') return []
    const merged = new Map<string, { name: string; parent: string; value: number }>()
    for (const category of wheelRes.data.categories) {
      const parent = bucketOf(category.category)
      for (const child of category.children) {
        if (!isFiniteNumber(child.totalAmount) || child.totalAmount <= 0) continue
        const key = `${parent}|${child.name}`
        const existing = merged.get(key)
        merged.set(key, { name: child.name, parent, value: (existing?.value ?? 0) + child.totalAmount })
      }
    }
    const byParent = new Map<string, { name: string; parent: string; value: number }[]>()
    for (const entry of merged.values()) byParent.set(entry.parent, [...(byParent.get(entry.parent) ?? []), entry])
    return [...byParent.entries()].flatMap(([parent, entries]) => {
      const bucketTotal = summaries.find((entry) => entry.category === parent)?.totalAmount ?? 0
      const color = innerData.find((entry) => entry.category === parent)?.color ?? '#94a3b8'
      return entries.sort((a, b) => b.value - a.value).slice(0, 5).map((entry) => ({
        ...entry, color, percentOfCategory: bucketTotal > 0 ? (entry.value / bucketTotal) * 100 : 0,
      }))
    })
  })()

  const hoverParent = hoverOuter?.split('|')[0] ?? null
  const effectiveHover = hoverParent ?? hoverInner
  const hoverOuterEntry = outerData.find((entry) => `${entry.parent}|${entry.name}` === hoverOuter) ?? null
  const focusCategory = effectiveHover ?? selected
  const focusSlice = summaries.find((entry) => entry.category === focusCategory) ?? null
  const activeInnerIndex = innerData.findIndex((entry) => entry.category === effectiveHover)
  const activeOuterIndex = outerData.findIndex((entry) => `${entry.parent}|${entry.name}` === hoverOuter)

  useEffect(() => { setSelected(null); setHoverInner(null); setHoverOuter(null); setDetail(null) }, [month])

  useEffect(() => {
    if (!selected) { setDetail(null); return }
    const controller = new AbortController()
    setDetail(null)
    setDetailError('')
    setExpanded([])
    apiFetch(`/api/analytics/categories/${encodeURIComponent(selected)}?month=${encodeURIComponent(month)}`,
      { signal: controller.signal })
      .then((response) => readJson<CategoryDetail>(response))
      .then((data) => { if (!controller.signal.aborted) setDetail(data) })
      .catch((failure) => {
        if (!controller.signal.aborted) {
          setDetailError(failure instanceof Error ? failure.message : 'Could not load this category.')
        }
      })
    return () => controller.abort()
  }, [apiFetch, month, selected])

  const dimmed = (category: string) =>
    (effectiveHover && effectiveHover !== category) || (!effectiveHover && selected && selected !== category)

  return (
    <>
      <div className="page-heading">
        <div><span className="eyebrow">SPENDING ANALYSIS</span><h1 className="page-title">Spend Wheel</h1>
          <p className="muted">Your month as a wagon wheel — hover to explore, click a slice for its bills and items.</p></div>
        <div className="panel month-bar">
          <span className="capture-title month-bar-label"><span className="metric-icon"><CalendarDays size={17} /></span>Month</span>
          <MonthSelect value={month} maxMonth={currentMonth} onChange={setMonth} label="Month" />
        </div>
      </div>

      {(summariesRes.status === 'loading' || wheelRes.status === 'loading') && (
        <p className="panel section-panel" role="status">Building your wheel…</p>
      )}
      {summariesRes.status === 'error' && <p className="panel section-panel form-error" role="alert">{summariesRes.message}</p>}
      {wheelRes.status === 'error' && <p className="panel section-panel form-error" role="alert">{wheelRes.message}</p>}

      {summariesRes.status === 'ready' && wheelRes.status === 'ready' && (
        <div className="spend-wheel-layout">
          <section className="panel section-panel wheel-panel-main">
            <div className="section-heading">
              <h2 className="capture-title"><MousePointerClick size={18} /> Wagon wheel</h2>
              <span className="small muted">{month}</span>
            </div>
            {total > 0 ? (
              <div className="wheel-wrap">
                <ResponsiveContainer width="100%" height={440}>
                  <PieChart>
                    <Tooltip content={<WheelTip total={total} />} />
                    <Pie data={innerData} dataKey="totalAmount" nameKey="category"
                      innerRadius={86} outerRadius={128} paddingAngle={2} stroke="var(--surface)" strokeWidth={2}
                      activeShape={renderActive} {...(activeInnerIndex >= 0 ? { activeIndex: activeInnerIndex } : {})}
                      onMouseEnter={(_, index) => setHoverInner(innerData[index].category)}
                      onMouseLeave={() => setHoverInner(null)}
                      onClick={(_, index) => setSelected(innerData[index].category)}>
                      {innerData.map((entry) => (
                        <Cell key={entry.category} fill={entry.color}
                          fillOpacity={dimmed(entry.category) ? 0.28 : 1} />
                      ))}
                    </Pie>
                    <Pie data={outerData} dataKey="value" nameKey="name"
                      innerRadius={138} outerRadius={186} paddingAngle={1} stroke="var(--surface)" strokeWidth={2}
                      activeShape={renderActive} {...(activeOuterIndex >= 0 ? { activeIndex: activeOuterIndex } : {})}
                      onMouseEnter={(_, index) => setHoverOuter(`${outerData[index].parent}|${outerData[index].name}`)}
                      onMouseLeave={() => setHoverOuter(null)}
                      onClick={(_, index) => setSelected(outerData[index].parent)}>
                      {outerData.map((entry) => (
                        <Cell key={`${entry.parent}-${entry.name}`} fill={entry.color}
                          fillOpacity={effectiveHover && effectiveHover !== entry.parent ? 0.15 : 0.62} />
                      ))}
                    </Pie>
                  </PieChart>
                </ResponsiveContainer>
                <div className="wheel-center" aria-live="polite">
                  <span className="small muted">{hoverOuterEntry?.name ?? focusSlice?.category ?? 'Total spend'}</span>
                  <strong className="money">{safeMoney(hoverOuterEntry?.value ?? focusSlice?.totalAmount ?? total)}</strong>
                  {focusSlice && !hoverOuterEntry && <MomPill value={focusSlice.momDeltaPct} />}
                  {hoverOuterEntry && <span className="small muted">in {hoverOuterEntry.parent}</span>}
                </div>
              </div>
            ) : (
              <p className="small muted capture-tip">No spend this month yet — the wheel fills in as bills are added.</p>
            )}
          </section>

          <div className="wheel-side">
            <section className="panel section-panel" aria-label="Category legend">
              <h2>Categories</h2>
              <ul className="wheel-legend">
                {summaries.filter((entry) => entry.totalAmount > 0).map((entry) => {
                  const color = innerData.find((slice) => slice.category === entry.category)?.color ?? '#94a3b8'
                  return (
                    <li key={entry.category}>
                      <button type="button" className="summary-row"
                        onMouseEnter={() => setHoverInner(entry.category)} onMouseLeave={() => setHoverInner(null)}
                        onClick={() => setSelected(entry.category)}>
                        <span><span className="chip-dot" style={{ background: color }} /> {entry.category}</span>
                        <span className="money">{safeMoney(entry.totalAmount)}</span>
                        <span className="small muted">{safePct(entry.percentShare)}</span>
                      </button>
                    </li>
                  )
                })}
              </ul>
              {total === 0 && <p className="small muted capture-tip">Nothing spent in {month} yet.</p>}
            </section>

            <section className="panel section-panel" aria-label="Category detail">
              {!selected && (
                <>
                  <h2>Deep-dive</h2>
                  <p className="small muted capture-tip">Hover or click a wheel slice to inspect a category here — its top merchant, biggest bill, and every transaction with line items.</p>
                </>
              )}
              {selected && detailError && <p role="alert" className="form-error">{detailError}</p>}
              {selected && !detail && !detailError && <p role="status" className="muted">Loading {selected}…</p>}
              {selected && detail && (
                <>
                  <div className="section-heading">
                    <h2>{detail.category}</h2>
                    <MomPill value={detail.momDeltaPct} />
                  </div>
                  <p className="small muted">
                    {safeMoney(detail.totalAmount)} · {isFiniteNumber(detail.transactionCount) ? detail.transactionCount : '—'} transactions
                  </p>
                  <div className="quick-summary wheel-quick">
                    <div><span className="small muted">Top merchant</span>
                      <strong>{detail.topMerchants[0]?.merchant ?? '—'}</strong>
                      {detail.topMerchants[0] && <span className="small muted money">{safeMoney(detail.topMerchants[0].totalAmount)}</span>}</div>
                    <div><span className="small muted">Biggest bill</span>
                      <strong className="money">{safeMoney(detail.biggestBill?.amount)}</strong>
                      {detail.biggestBill && <span className="small muted">{detail.biggestBill.merchant} · {displayDate(detail.biggestBill.date)}</span>}</div>
                  </div>
                  {detail.transactions.length === 0 ? (
                    <p className="small muted capture-tip">No transactions in this category for the selected month.</p>
                  ) : (
                    <ul className="drawer-txns">
                      {detail.transactions.map((txn) => {
                        const isOpen = expanded.includes(txn.id)
                        return (
                          <li key={txn.id} className="drawer-txn">
                            <div className="drawer-txn-main">
                              <span className="drawer-txn-merchant">
                                {txn.items.length > 0 && (
                                  <button type="button" className="icon-button inline-toggle"
                                    aria-expanded={isOpen} aria-label={`${isOpen ? 'Hide' : 'Show'} items for ${txn.merchant}`}
                                    onClick={() => setExpanded((current) => isOpen
                                      ? current.filter((id) => id !== txn.id) : [...current, txn.id])}>
                                    {isOpen ? <ChevronDown size={15} /> : <ChevronRight size={15} />}
                                  </button>
                                )}
                                <strong>{txn.merchant}</strong>
                                <small className="transaction-note">{displayDate(txn.date)}{txn.items.length > 0 && ` · ${txn.items.length} item${txn.items.length === 1 ? '' : 's'}`}</small>
                              </span>
                               <span className="money bold">{safeMoney(txn.amount, '−')}</span>
                            </div>
                            {isOpen && txn.items.length > 0 && (
                              <table className="data-table item-table drawer-items">
                                <thead><tr><th>Item</th><th>Qty</th><th>Rate</th><th>Total</th></tr></thead>
                                <tbody>{txn.items.map((item) => (
                                  <tr key={item.id}>
                                    <th scope="row">{item.itemName}</th>
                                     <td>{isFiniteNumber(item.quantity) ? item.quantity : '—'}</td>
                                     <td className="money">{safeMoney(item.unitPrice)}</td>
                                     <td className="money">{safeMoney(item.totalPrice)}</td>
                                  </tr>
                                ))}</tbody>
                              </table>
                            )}
                          </li>
                        )
                      })}
                    </ul>
                  )}
                </>
              )}
            </section>
          </div>
        </div>
      )}
    </>
  )
}
