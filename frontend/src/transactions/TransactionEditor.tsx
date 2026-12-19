import { useState, type FormEvent } from 'react'
import { useSession } from '../auth/session'
import { jsonOptions, readJson } from '../data/api'
import { todayInIndia } from '../data/format'
import type { Transaction } from './types'

export function TransactionEditor({ entry, onCancel, onSaved }: {
  entry: Transaction | null; onCancel: () => void; onSaved: () => void
}) {
  const { apiFetch } = useSession()
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const [confirmDelete, setConfirmDelete] = useState(false)
  const path = entry ? `/api/transactions/${entry.id}` : '/api/transactions'

  async function save(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const fields = new FormData(event.currentTarget)
    const value = (key: string) => String(fields.get(key) ?? '').trim()
    setBusy(true)
    setError('')
    try {
      await readJson(await apiFetch(path, jsonOptions(entry ? 'PUT' : 'POST', {
        date: value('date'), merchant: value('merchant'), direction: value('direction'),
        amount: value('amount'), category: value('category') || null, note: value('note') || null,
        paymentMode: value('paymentMode') || null, tax: value('tax') || null,
      })))
      onSaved()
    } catch (failure) {
      setError(failure instanceof Error ? failure.message : 'Unable to save transaction.')
    } finally {
      setBusy(false)
    }
  }

  async function remove() {
    setBusy(true)
    setError('')
    try {
      await readJson(await apiFetch(path, { method: 'DELETE' }))
      onSaved()
    } catch (failure) {
      setError(failure instanceof Error ? failure.message : 'Unable to delete transaction.')
    } finally {
      setBusy(false)
    }
  }

  return (
    <section className="panel section-panel" aria-labelledby="transaction-form-title">
      <div className="section-heading"><h2 id="transaction-form-title">{entry ? 'Edit transaction' : 'Add transaction'}</h2>
        <button type="button" className="secondary-button" onClick={onCancel} disabled={busy}>Cancel</button></div>
      <form onSubmit={save} className="statement-form">
        <fieldset disabled={busy || confirmDelete} className="form-grid">
          <label className="control-label">Merchant
            <input className="control" name="merchant" defaultValue={entry?.merchant} maxLength={200} required />
          </label>
          <label className="control-label">Date
            <input className="control" name="date" type="date" defaultValue={entry?.date ?? todayInIndia()}
              min="0001-01-01" max="9999-12-31" required />
          </label>
          <label className="control-label">Amount (₹)
            <input className="control" name="amount" type="number" defaultValue={entry?.amount}
              min="0.01" max="999999999999.99" step="0.01" required />
          </label>
          <label className="control-label">Direction
            <select className="control" name="direction" defaultValue={entry?.direction ?? 'EXPENSE'}>
              <option value="EXPENSE">Expense</option><option value="INCOME">Income</option>
            </select>
          </label>
          <label className="control-label">Category
            <input className="control" name="category" defaultValue={entry?.category ?? ''} maxLength={100} />
            {!entry && <span className="small muted">Leave blank for an automatic suggestion.</span>}
          </label>
          <label className="control-label">Payment mode
            <input className="control" name="paymentMode" defaultValue={entry?.paymentMode ?? ''} maxLength={50} />
          </label>
          <label className="control-label">Tax (₹)
            <input className="control" name="tax" type="number" defaultValue={entry?.tax ?? ''}
              min="0" max="999999999999.99" step="0.01" />
          </label>
          <label className="control-label">Note
            <input className="control" name="note" defaultValue={entry?.note ?? ''} maxLength={1000} />
          </label>
        </fieldset>
        {error && <p role="alert" className="form-error">{error}</p>}
        <div className="form-actions">
          <button className="primary-button" disabled={busy || confirmDelete}>{busy ? 'Working…' : 'Save transaction'}</button>
          {entry && !confirmDelete && (
            <button className="secondary-button danger" type="button" disabled={busy}
              onClick={() => setConfirmDelete(true)}>Delete transaction</button>
          )}
          {confirmDelete && (
            <>
              <span className="small muted">Permanently delete this transaction?</span>
              <button className="secondary-button danger" type="button" disabled={busy} onClick={remove}>Confirm delete</button>
              <button className="secondary-button" type="button" disabled={busy} onClick={() => setConfirmDelete(false)}>Keep transaction</button>
            </>
          )}
        </div>
      </form>
    </section>
  )
}
