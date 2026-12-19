import { Check, ChevronDown, ChevronRight, Pencil, Plus, Search, SlidersHorizontal, X } from 'lucide-react'
import { Fragment, useEffect, useRef, useState, type FormEvent } from 'react'
import { useLocation } from 'react-router-dom'
import { useSession } from '../auth/session'
import { jsonOptions, readJson, useResource } from '../data/api'
import { displayDate, rupees } from '../data/format'
import { CsvImport } from './CsvImport'
import { TransactionEditor } from './TransactionEditor'
import type { Transaction } from './types'

type Page = { items: Transaction[]; total: number }
const pageSize = 20

function CategoryCell({ entry, onUpdated }: { entry: Transaction; onUpdated: () => void }) {
  const { apiFetch } = useSession()
  const [value, setValue] = useState(entry.category ?? '')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')

  async function save(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (busy || value.trim() === (entry.category ?? '')) return
    setBusy(true)
    setError('')
    try {
      await readJson(await apiFetch(`/api/transactions/${entry.id}/category`,
        jsonOptions('PATCH', { category: value.trim() || null })))
      onUpdated()
    } catch (failure) {
      setError(failure instanceof Error ? failure.message : 'Unable to update category.')
    } finally {
      setBusy(false)
    }
  }

  return <form className="category-form" onSubmit={save} onClick={(event) => event.stopPropagation()}>
    <div className="category-control">
      <input className="control" aria-label={`Category for ${entry.merchant}`} value={value} disabled={busy}
        placeholder="Uncategorized" maxLength={100} onChange={(event) => setValue(event.target.value)} />
      {value.trim() !== (entry.category ?? '') && (
        <button className="icon-button" aria-label={`Save category for ${entry.merchant}`} disabled={busy}><Check size={16} /></button>
      )}
    </div>
    {error && <p className="form-error" role="alert">{error}</p>}
  </form>
}

type FilterValues = { search: string; category: string; direction: string; from: string; to: string }

const FILTER_CATEGORIES = ['Groceries', 'Food & Dining', 'Subscriptions', 'Medicine & Health',
  'Transport', 'Utilities', 'Shopping', 'Entertainment', 'Other']

function buildParams(values: FilterValues): string {
  const params = new URLSearchParams()
  for (const [key, value] of Object.entries(values)) {
    if (value.trim()) params.set(key, value.trim())
  }
  return params.toString()
}

export function TransactionsPage() {
  const location = useLocation()
  const [initialParams] = useState(() => new URLSearchParams(location.search))
  const [page, setPage] = useState(0)
  const [filters, setFilters] = useState(() => buildParams({
    search: initialParams.get('search') ?? '', category: initialParams.get('category') ?? '',
    direction: initialParams.get('direction') ?? '', from: initialParams.get('from') ?? '',
    to: initialParams.get('to') ?? '',
  }))
  const [searchText, setSearchText] = useState(initialParams.get('search') ?? '')
  const [categoryText, setCategoryText] = useState(initialParams.get('category') ?? '')
  const [direction, setDirection] = useState(initialParams.get('direction') ?? '')
  const [fromDate, setFromDate] = useState(initialParams.get('from') ?? '')
  const [toDate, setToDate] = useState(initialParams.get('to') ?? '')
  const debounce = useRef<number | undefined>(undefined)
  const [revision, setRevision] = useState(0)
  const [editing, setEditing] = useState<Transaction | null | undefined>(undefined)
  const [expanded, setExpanded] = useState<string[]>([])
  const result = useResource<Page>(`/api/transactions?page=${page}&size=${pageSize}&${filters}`, revision)

  const [popOpen, setPopOpen] = useState(false)
  const [draftCategory, setDraftCategory] = useState('')
  const [draftDirection, setDraftDirection] = useState('')
  const [draftFrom, setDraftFrom] = useState('')
  const [draftTo, setDraftTo] = useState('')
  const popoverRef = useRef<HTMLDivElement>(null)
  const latestFilters = useRef({ category: categoryText, direction, from: fromDate, to: toDate })

  useEffect(() => {
    latestFilters.current = { category: categoryText, direction, from: fromDate, to: toDate }
  })

  function commit(values: FilterValues) {
    window.clearTimeout(debounce.current)
    setPage(0)
    setFilters(buildParams(values))
  }

  // Live search: debounce typing; other filters apply immediately via commit().
  useEffect(() => {
    window.clearTimeout(debounce.current)
    debounce.current = window.setTimeout(() => {
      setPage(0)
      setFilters(buildParams({ search: searchText, ...latestFilters.current }))
    }, 350)
    return () => window.clearTimeout(debounce.current)
  }, [searchText])

  const activeCount = [categoryText, direction, fromDate, toDate].filter(Boolean).length

  function openPopover() {
    setDraftCategory(categoryText)
    setDraftDirection(direction)
    setDraftFrom(fromDate)
    setDraftTo(toDate)
    setPopOpen(true)
  }

  function applyPopover() {
    setCategoryText(draftCategory)
    setDirection(draftDirection)
    setFromDate(draftFrom)
    setToDate(draftTo)
    commit({ search: searchText, category: draftCategory, direction: draftDirection, from: draftFrom, to: draftTo })
    setPopOpen(false)
  }

  function resetPopover() {
    setDraftCategory('')
    setDraftDirection('')
    setDraftFrom('')
    setDraftTo('')
    setCategoryText('')
    setDirection('')
    setFromDate('')
    setToDate('')
    commit({ search: searchText, category: '', direction: '', from: '', to: '' })
    setPopOpen(false)
  }

  function clearAll() {
    setCategoryText('')
    setDirection('')
    setFromDate('')
    setToDate('')
    commit({ search: searchText, category: '', direction: '', from: '', to: '' })
  }

  function removeFilter(key: 'category' | 'direction' | 'from' | 'to') {
    const next = { ...latestFilters.current, [key]: '' }
    if (key === 'category') setCategoryText('')
    if (key === 'direction') setDirection('')
    if (key === 'from') setFromDate('')
    if (key === 'to') setToDate('')
    commit({ search: searchText, ...next })
  }

  useEffect(() => {
    if (!popOpen) return
    function onPointerDown(event: MouseEvent) {
      if (popoverRef.current && !popoverRef.current.contains(event.target as Node)) setPopOpen(false)
    }
    function onKey(event: KeyboardEvent) { if (event.key === 'Escape') setPopOpen(false) }
    document.addEventListener('mousedown', onPointerDown)
    document.addEventListener('keydown', onKey)
    return () => {
      document.removeEventListener('mousedown', onPointerDown)
      document.removeEventListener('keydown', onKey)
    }
  }, [popOpen])

  function reload() {
    setRevision((previous) => previous + 1)
  }

  function edit(entry: Transaction | null) {
    setEditing(entry)
    window.scrollTo({ top: 0, behavior: 'smooth' })
  }

  return (
    <>
      <div className="page-heading">
        <div><span className="eyebrow">SPENDING ACTIVITY</span><h1 className="page-title">Transactions</h1>
          <p className="muted">Search and record transactions. Category corrections teach SpendPulse your merchant preferences.</p></div>
        <button className="primary-button" onClick={() => edit(null)} disabled={editing !== undefined}><Plus size={18} /> Add transaction</button>
      </div>
      {editing !== undefined && <TransactionEditor key={editing?.id ?? 'new'} entry={editing}
        onCancel={() => setEditing(undefined)} onSaved={() => { setEditing(undefined); setPage(0); reload() }} />}
      <CsvImport onImported={() => { setPage(0); reload() }} />
      <section className="panel section-panel">
        <h2>Transaction history</h2>
        <form className="filter-toolbar" onSubmit={(event) => { event.preventDefault(); commit({ search: searchText, ...latestFilters.current }) }}>
          <div className="filter-search">
            <span className="search-wrap">
              <Search size={16} className="search-icon" aria-hidden="true" />
              <input className="control filter-control" name="search" type="search" aria-label="Search transactions"
                placeholder="Search merchant, note, or item..." maxLength={200} value={searchText}
                onChange={(event) => setSearchText(event.target.value)} />
            </span>
          </div>
          <div className="filter-pop-wrap" ref={popoverRef}>
            <button type="button" className="secondary-button toolbar-btn" aria-haspopup="dialog" aria-expanded={popOpen}
              onClick={() => (popOpen ? setPopOpen(false) : openPopover())}>
              <SlidersHorizontal size={16} /> Filters{activeCount > 0 && <span className="filter-badge">({activeCount})</span>}
            </button>
            {activeCount > 0 && (
              <button type="button" className="clear-all" onClick={clearAll}>Clear all</button>
            )}
            {popOpen && (
              <div className="filter-popover" role="dialog" aria-label="Transaction filters">
                <label className="control-label">Category
                  <select className="control filter-control" value={draftCategory} onChange={(event) => setDraftCategory(event.target.value)}>
                    <option value="">All categories</option>
                    {FILTER_CATEGORIES.map((name) => <option key={name} value={name}>{name}</option>)}
                  </select>
                </label>
                <label className="control-label">Direction
                  <select className="control filter-control" value={draftDirection} onChange={(event) => setDraftDirection(event.target.value)}>
                    <option value="">All directions</option>
                    <option value="EXPENSE">Debit</option>
                    <option value="INCOME">Credit</option>
                  </select>
                </label>
                <div className="popover-dates">
                  <label className="control-label">From
                    <input className="control filter-control" type="date" value={draftFrom}
                      onChange={(event) => setDraftFrom(event.target.value)} />
                  </label>
                  <label className="control-label">Through
                    <input className="control filter-control" type="date" value={draftTo}
                      onChange={(event) => setDraftTo(event.target.value)} />
                  </label>
                </div>
                <div className="popover-footer">
                  <button type="button" className="ghost-button" onClick={resetPopover}>Reset</button>
                  <button type="button" className="primary-button toolbar-btn" onClick={applyPopover}>Apply filters</button>
                </div>
              </div>
            )}
          </div>
        </form>
        {activeCount > 0 && (
          <div className="chip-row" aria-label="Active filters">
            {categoryText && (
              <span className="filter-chip">Category: {categoryText}
                <button type="button" aria-label="Remove category filter" onClick={() => removeFilter('category')}><X size={13} /></button></span>
            )}
            {direction && (
              <span className="filter-chip">Direction: {direction === 'EXPENSE' ? 'Debit' : 'Credit'}
                <button type="button" aria-label="Remove direction filter" onClick={() => removeFilter('direction')}><X size={13} /></button></span>
            )}
            {fromDate && (
              <span className="filter-chip">From: {displayDate(fromDate)}
                <button type="button" aria-label="Remove start date filter" onClick={() => removeFilter('from')}><X size={13} /></button></span>
            )}
            {toDate && (
              <span className="filter-chip">Through: {displayDate(toDate)}
                <button type="button" aria-label="Remove end date filter" onClick={() => removeFilter('to')}><X size={13} /></button></span>
            )}
          </div>
        )}
        {result.status === 'loading' && <p role="status" className="muted">Loading transactions…</p>}
        {result.status === 'error' && <p role="alert" className="form-error">{result.message}</p>}
        {result.status === 'ready' && (
          <>
            {result.data.items.length === 0 ? <p className="muted">No transactions on this page.</p> : (
              <div className="table-scroll">
                <table className="data-table transactions-table">
                  <colgroup>
                    <col style={{ width: '13%' }} /><col style={{ width: '35%' }} /><col style={{ width: '19%' }} />
                    <col style={{ width: '11%' }} /><col style={{ width: '16%' }} /><col style={{ width: '6%' }} />
                  </colgroup>
                  <thead><tr><th>Date</th><th>Merchant</th><th>Category</th><th>Direction</th><th className="amount-cell">Amount</th><th><span className="sr-only">Actions</span></th></tr></thead>
                  <tbody>{result.data.items.map((entry) => {
                    const hasItems = Boolean(entry.items?.length)
                    const isOpen = expanded.includes(entry.id)
                    const toggle = () => {
                      if (hasItems) {
                        setExpanded((current) => isOpen
                          ? current.filter((id) => id !== entry.id) : [...current, entry.id])
                      }
                    }
                    return (
                    <Fragment key={entry.id}>
                    <tr onClick={toggle} className={hasItems ? 'expandable-row' : undefined}>
                      <td className="nowrap-cell">{displayDate(entry.date)}</td>
                      <th scope="row" className="merchant-cell">
                        <span className="merchant-main">
                          {hasItems && (
                            <button className="icon-button inline-toggle" type="button" aria-expanded={isOpen}
                              aria-label={`${isOpen ? 'Hide' : 'Show'} line items for ${entry.merchant}`}
                              onClick={(event) => { event.stopPropagation(); toggle() }}>
                              {isOpen ? <ChevronDown size={15} /> : <ChevronRight size={15} />}
                            </button>
                          )}
                          <span className="merchant-text">
                            <span className="merchant-title" title={entry.merchant}>{entry.merchant}</span>
                            {(entry.note || hasItems) && (
                              <small className="merchant-caption">
                                {[entry.note, hasItems ? `${entry.items!.length} line ${entry.items!.length === 1 ? 'item' : 'items'}` : null]
                                  .filter(Boolean).join(' · ')}
                              </small>
                            )}
                          </span>
                        </span>
                      </th>
                      <td><CategoryCell key={`${entry.id}:${entry.category}`} entry={entry} onUpdated={reload} /></td>
                      <td><span className={`direction-tag ${entry.direction === 'INCOME' ? 'income' : ''}`}>
                        {entry.direction === 'INCOME' ? 'Income' : 'Expense'}
                      </span></td>
                      <td className="money amount-cell">{entry.direction === 'EXPENSE' ? '−' : '+'}{rupees(entry.amount)}</td>
                      <td onClick={(event) => event.stopPropagation()}><button className="icon-button" aria-label={`Edit ${entry.merchant}`} onClick={() => edit(entry)}
                        disabled={editing !== undefined}><Pencil size={16} /></button></td>
                    </tr>
                    {hasItems && isOpen && (
                      <tr key={`${entry.id}-items`} className="item-detail-row">
                        <td colSpan={6}>
                          <table className="data-table item-table">
                            <thead><tr><th>Item</th><th>Qty</th><th>Rate</th><th>Total</th><th>Category</th></tr></thead>
                            <tbody>{entry.items!.map((item) => (
                              <tr key={item.id}>
                                <th scope="row">{item.itemName}</th>
                                <td>{item.quantity === null ? '—' : item.quantity}</td>
                                <td className="money">{item.unitPrice === null ? '—' : rupees(item.unitPrice)}</td>
                                <td className="money">{rupees(item.totalPrice)}</td>
                                <td>{item.category ?? 'Uncategorized'}</td>
                              </tr>
                            ))}</tbody>
                          </table>
                        </td>
                      </tr>
                    )}
                    </Fragment>
                    )
                  })}</tbody>
                </table>
              </div>
            )}
            <div className="pagination-bar">
              <span className="small muted">{result.data.total} {result.data.total === 1 ? 'transaction' : 'transactions'} · Page {page + 1}</span>
              <div className="form-actions pagination-actions">
                <button className="secondary-button" disabled={page === 0} onClick={() => setPage(page - 1)}>Previous</button>
                <button className="secondary-button" disabled={(page + 1) * pageSize >= result.data.total}
                  onClick={() => setPage(page + 1)}>Next</button>
              </div>
            </div>
          </>
        )}
      </section>
    </>
  )
}
