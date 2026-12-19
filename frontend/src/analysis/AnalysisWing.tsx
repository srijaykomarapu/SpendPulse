import {
  ArrowRight, ArrowUpRight, Car, ChartPie, ChevronDown, ChevronRight, Clapperboard, LayoutGrid, Pill, ReceiptText, Repeat,
  Search, ShoppingBag, ShoppingBasket, TrendingDown, TrendingUp, UtensilsCrossed, X, Zap,
  type LucideIcon,
} from 'lucide-react'
import { useEffect, useState } from 'react'
import { Link } from 'react-router-dom'
import { MonthSelect } from '../components/MonthSelect'
import { useSession } from '../auth/session'
import { readJson, useResource } from '../data/api'
import { displayDate, rupees, todayInIndia } from '../data/format'

const CATEGORY_ICONS: Record<string, LucideIcon> = {
  Groceries: ShoppingBasket,
  'Food & Dining': UtensilsCrossed,
  Subscriptions: Repeat,
  'Medicine & Health': Pill,
  Transport: Car,
  Utilities: Zap,
  Shopping: ShoppingBag,
  Entertainment: Clapperboard,
  Other: LayoutGrid,
}

type CategorySummary = {
  category: string
  totalAmount: number
  transactionCount: number
  percentShare: number
  momDeltaPct: number | null
}

type ItemDetail = {
  id: number
  itemName: string
  quantity: number | null
  unitPrice: number | null
  totalPrice: number
  category: string | null
  ocrConfidence: number | null
}

type TxnDetail = {
  id: string
  date: string
  merchant: string
  amount: number
  category: string | null
  note: string | null
  paymentMode: string | null
  source: string
  items: ItemDetail[]
}

type CategoryDetail = {
  category: string
  totalAmount: number
  transactionCount: number
  momDeltaPct: number | null
  previousTotalAmount: number
  transactions: TxnDetail[]
  topMerchants: { merchant: string; totalAmount: number; transactionCount: number; percentOfCategory: number }[]
  biggestBill: { id: string; date: string; merchant: string; amount: number; itemCount: number } | null
  anomalyCount: number
}

function MomPill({ value }: { value: number | null }) {
  if (value === null) return <span className="confidence medium">New</span>
  const Icon = value > 0 ? TrendingUp : value < 0 ? TrendingDown : null
  const tone = value > 0 ? 'mom-up' : value < 0 ? 'mom-down' : ''
  return (
    <span className={`confidence ${tone}`}>
      {Icon && <Icon size={12} aria-hidden="true" />} {value > 0 ? '+' : ''}{value.toFixed(1)}% MoM
    </span>
  )
}

export function AnalysisWing() {
  const { apiFetch } = useSession()
  const currentMonth = todayInIndia().slice(0, 7)
  const [month, setMonth] = useState(currentMonth)
  const [selected, setSelected] = useState<string | null>(null)
  const [detail, setDetail] = useState<CategoryDetail | null>(null)
  const [detailError, setDetailError] = useState('')
  const [detailLoading, setDetailLoading] = useState(false)
  const [search, setSearch] = useState('')
  const [expanded, setExpanded] = useState<string[]>([])

  const categories = useResource<CategorySummary[]>(`/api/analytics/categories?month=${encodeURIComponent(month)}`)
  const summaries = categories.status === 'ready' ? categories.data : []

  useEffect(() => { setSelected(null); setDetail(null) }, [month])



  useEffect(() => {
    if (!selected) return
    const controller = new AbortController()
    setDetail(null)
    setDetailError('')
    setSearch('')
    setExpanded([])
    setDetailLoading(true)
    apiFetch(`/api/analytics/categories/${encodeURIComponent(selected)}?month=${encodeURIComponent(month)}`,
      { signal: controller.signal })
      .then((response) => readJson<CategoryDetail>(response))
      .then((data) => {
        if (controller.signal.aborted) return
        setDetail(data)
      })
      .catch((failure) => {
        if (!controller.signal.aborted) {
          setDetailError(failure instanceof Error ? failure.message : 'Could not load this category.')
        }
      })
      .finally(() => { if (!controller.signal.aborted) setDetailLoading(false) })
    return () => controller.abort()
  }, [apiFetch, month, selected])

  useEffect(() => {
    if (!selected) return
    function onKey(event: KeyboardEvent) { if (event.key === 'Escape') setSelected(null) }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [selected])

  const totalSpend = summaries.reduce((sum, entry) => sum + entry.totalAmount, 0)
  const filteredTransactions = detail?.transactions.filter((txn) => {
    const needle = search.trim().toLowerCase()
    if (!needle) return true
    return txn.merchant.toLowerCase().includes(needle)
      || (txn.note ?? '').toLowerCase().includes(needle)
      || txn.items.some((item) => item.itemName.toLowerCase().includes(needle))
  }) ?? []

  return (
    <>
      <div className="page-heading">
        <div><span className="eyebrow">SPENDING ANALYSIS</span><h1 className="page-title">Analysis Wing</h1>
          <p className="muted">Browse your fixed spending categories and open any card for its bills and line items.</p></div>
        <div className="header-filters">
          <label className="control-label">Reporting month
            <MonthSelect value={month} maxMonth={currentMonth} onChange={setMonth} label="Reporting month" />
          </label>
          {month !== currentMonth && (
            <button type="button" className="secondary-button toolbar-btn" onClick={() => setMonth(currentMonth)}>This month</button>
          )}
        </div>
      </div>

      {categories.status === 'loading' && <p className="panel section-panel" role="status">Loading categories…</p>}
      {categories.status === 'error' && <p className="panel section-panel form-error" role="alert">{categories.message}</p>}

      <section className="panel section-panel explorer-summary">
        <span className="small muted">Total monthly spend</span>
        <strong className="explorer-total money">{rupees(totalSpend)}</strong>
        <span className="small muted">{month} · {summaries.reduce((sum, entry) => sum + entry.transactionCount, 0)} expenses</span>
      </section>

      <Link to="/wheel" className="panel wagon-wheel-link">
        <span className="capture-title">
          <span className="metric-icon"><ChartPie size={19} /></span>
          <span>
            <strong>Wagon Wheel</strong>
            <small className="transaction-note">Your month as concentric category &amp; merchant rings</small>
          </span>
        </span>
        <ArrowRight size={18} aria-hidden="true" />
      </Link>


      {categories.status === 'ready' && (
        <div className="category-grid">
          {summaries.map((entry) => {
            const Icon = CATEGORY_ICONS[entry.category] ?? LayoutGrid
            return (
              <button key={entry.category} type="button" className="panel category-card" onClick={() => setSelected(entry.category)}
                aria-haspopup="dialog">
                <span className="section-heading">
                  <span className="capture-title"><span className="metric-icon"><Icon size={19} /></span>{entry.category}</span>
                  <ChevronRight size={16} className="muted" aria-hidden="true" />
                </span>
                <span className="category-amount money">{rupees(entry.totalAmount)}</span>
                <span className="category-meta">
                  <span>{entry.transactionCount} {entry.transactionCount === 1 ? 'transaction' : 'transactions'}</span>
                  <span className="money">{entry.percentShare.toFixed(1)}% of month</span>
                </span>
                <span className="category-mom"><MomPill value={entry.momDeltaPct} /></span>
              </button>
            )
          })}
        </div>
      )}

      {selected && (
        <div className="drawer-backdrop" onClick={(event) => { if (event.target === event.currentTarget) setSelected(null) }}>
          <section className="drawer-panel" role="dialog" aria-modal="true" aria-label={`${selected} details`}>
            <header className="drawer-header">
              <span className="capture-title">
                <span className="metric-icon">{(() => { const Icon = CATEGORY_ICONS[selected] ?? LayoutGrid; return <Icon size={19} /> })()}</span>
                <span>
                  <h2>{selected}</h2>
                  {detail && <span className="small muted">{rupees(detail.totalAmount)} total · {detail.transactionCount} transactions</span>}
                </span>
              </span>
              <span className="form-actions">
                {detail && <MomPill value={detail.momDeltaPct} />}
                <button type="button" className="icon-button" aria-label={`Close ${selected} details`} onClick={() => setSelected(null)}>
                  <X size={17} />
                </button>
              </span>
            </header>

            {detailLoading && <p role="status" className="muted drawer-body">Loading {selected}…</p>}
            {detailError && <p role="alert" className="form-error drawer-body">{detailError}</p>}

            {detail && (
              <div className="drawer-body">
                <div className="quick-summary">
                  <div><span className="small muted">Top merchant</span>
                    <strong>{detail.topMerchants[0]?.merchant ?? '—'}</strong>
                    {detail.topMerchants[0] && <span className="small muted money">{rupees(detail.topMerchants[0].totalAmount)}</span>}</div>
                  <div><span className="small muted">Transactions</span><strong>{detail.transactionCount}</strong></div>
                  <div><span className="small muted">Biggest bill</span>
                    <strong className="money">{detail.biggestBill ? rupees(detail.biggestBill.amount) : '—'}</strong>
                    {detail.biggestBill && <span className="small muted">{detail.biggestBill.merchant} · {displayDate(detail.biggestBill.date)}</span>}</div>
                  <div><span className="small muted">Flagged anomalies</span><strong>{detail.anomalyCount}</strong></div>
                </div>

                <div className="drawer-tools">
                  <label className="control-label drawer-search">
                    <span className="sr-only">Search this category by merchant or item</span>
                    <span className="search-field">
                      <Search size={16} aria-hidden="true" />
                      <input className="control" type="search" placeholder="Search merchant or item…" value={search}
                        onChange={(event) => setSearch(event.target.value)} />
                    </span>
                  </label>
                  <Link className="text-link" to={`/transactions?category=${encodeURIComponent(selected)}`}>
                    Full Transactions table <ArrowUpRight size={15} />
                  </Link>
                </div>

                {filteredTransactions.length === 0 ? (
                  <p className="small muted capture-tip">
                    {detail.transactions.length === 0 ? 'No transactions in this category for the selected month.' : 'No transactions match your search.'}
                  </p>
                ) : (
                  <ul className="drawer-txns">
                    {filteredTransactions.map((txn) => {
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
                              <small className="transaction-note">
                                {displayDate(txn.date)}{txn.note ? ` · ${txn.note}` : ''}
                                {txn.items.length > 0 && ` · ${txn.items.length} item${txn.items.length === 1 ? '' : 's'}`}
                              </small>
                            </span>
                            <span className="money bold">−{rupees(txn.amount)}</span>
                          </div>
                          {isOpen && txn.items.length > 0 && (
                            <table className="data-table item-table drawer-items">
                              <thead><tr><th>Item</th><th>Qty</th><th>Rate</th><th>Total</th></tr></thead>
                              <tbody>{txn.items.map((item) => (
                                <tr key={item.id}>
                                  <th scope="row">{item.itemName}{item.category && <small className="transaction-note">{item.category}</small>}</th>
                                  <td>{item.quantity === null ? '—' : item.quantity}</td>
                                  <td className="money">{item.unitPrice === null ? '—' : rupees(item.unitPrice)}</td>
                                  <td className="money">{rupees(item.totalPrice)}</td>
                                </tr>
                              ))}</tbody>
                            </table>
                          )}
                        </li>
                      )
                    })}
                  </ul>
                )}

                <p className="small muted capture-tip">
                  <ReceiptText size={13} aria-hidden="true" /> Bills with scanned products expand inline.
                  {detail.previousTotalAmount > 0 && <> Previous month: {rupees(detail.previousTotalAmount)}.</>}
                </p>
              </div>
            )}
          </section>
        </div>
      )}
    </>
  )
}
