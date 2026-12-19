import { Check, ClipboardPenLine, Plus, Sparkles, Trash2, X } from 'lucide-react'
import { useRef, useState, type FormEvent } from 'react'
import { useSession } from '../auth/session'
import { jsonOptions, readJson } from '../data/api'
import { useCategorySuggestion } from '../model/category'
import type { CaptureSource, Draft, FieldValue, ReceiptItem, ReceiptMetadata } from './types'

type EditableItem = {
  itemName: string
  quantity: string
  unitPrice: string
  totalPrice: string
  category: string
  confidence: number
}

const toEditable = (item: ReceiptItem): EditableItem => ({
  itemName: item.item_name,
  quantity: item.quantity === null ? '' : String(item.quantity),
  unitPrice: item.unit_price === null ? '' : String(item.unit_price),
  totalPrice: String(item.total_price),
  category: item.category ?? '',
  confidence: item.confidence,
})

function Confidence({ field }: { field: FieldValue }) {
  const level = field.confidence > 0.85 ? 'high' : field.confidence >= 0.6 ? 'medium' : 'low'
  const score = Math.round(field.confidence * 1000) / 10
  return <span className={`confidence ${level}`} aria-label={field.value ? `${score}% extraction confidence` : 'Not extracted'}>
    {field.value ? `${score}%` : 'Not extracted'}
  </span>
}

export function ReviewCard({ draft, source, receipt, items = [], onSaved, onDiscard }: {
  draft: Draft
  source: CaptureSource
  receipt?: ReceiptMetadata
  items?: ReceiptItem[]
  onSaved: () => void
  onDiscard: () => void
}) {
  const { apiFetch } = useSession()
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const [rows, setRows] = useState<EditableItem[]>(() => items.map(toEditable))
  const form = useRef<HTMLFormElement>(null)
  const suggestion = useCategorySuggestion(draft)

  function updateRow(index: number, patch: Partial<EditableItem>) {
    setRows((current) => current.map((row, rowIndex) => rowIndex === index ? { ...row, ...patch } : row))
  }

  function payloadItems(): { itemName: string; quantity: number | null; unitPrice: number | null;
    totalPrice: number; category: string | null; ocrConfidence: number }[] | null {
    const kept = rows.filter((row) => row.itemName.trim() || row.totalPrice.trim())
    for (const row of kept) {
      if (!row.itemName.trim() || !(Number(row.totalPrice) > 0)) {
        setError('Each kept line item needs a name and a positive total price.')
        return null
      }
    }
    return kept.map((row) => ({
      itemName: row.itemName.trim(),
      quantity: row.quantity.trim() ? Number(row.quantity) : null,
      unitPrice: row.unitPrice.trim() ? Number(row.unitPrice) : null,
      totalPrice: Number(row.totalPrice),
      category: row.category.trim() || null,
      ocrConfidence: row.confidence,
    }))
  }

  async function save(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const fields = new FormData(event.currentTarget)
    const value = (key: string) => String(fields.get(key) ?? '').trim()
    const lineItems = payloadItems()
    if (lineItems === null) return
    setBusy(true)
    setError('')
    try {
      await readJson(await apiFetch('/api/transactions/review', jsonOptions('POST', {
        source, ...receipt, suggestionReviewed: suggestion.reviewed(fields),
        detectedMerchant: draft.merchant.value, transaction: {
          merchant: value('merchant'), date: value('date'), amount: value('amount'),
          tax: value('tax') || null, category: value('category') || null,
          direction: value('direction'), paymentMode: value('paymentMode') || null, note: value('note') || null,
          items: lineItems,
        },
      })))
      onSaved()
    } catch (failure) {
      setError(failure instanceof Error ? failure.message : 'Could not save the transaction.')
    } finally {
      setBusy(false)
    }
  }

  return (
    <section className="panel section-panel review-card" aria-label="Review transaction">
      <div className="section-heading"><div><h2 className="capture-title"><ClipboardPenLine size={19} /> Review transaction</h2>
        <p className="small muted">Correct any extracted fields before saving. Confidence values describe the original extraction. Correcting the store name teaches SpendPulse that alias for future bills.</p></div>
        <span className="direction-tag">{source === 'RECEIPT' ? 'Receipt' : source}</span></div>
      <form className="statement-form" ref={form} onSubmit={save}>
        <fieldset className="form-grid" disabled={busy}>
          <label className="control-label"><span className="review-label">Merchant <Confidence field={draft.merchant} /></span>
            <input className="control" name="merchant" defaultValue={draft.merchant.value ?? ''} maxLength={200} required />
          </label>
          <label className="control-label"><span className="review-label">Date <Confidence field={draft.date} /></span>
            <input className="control" name="date" type="date" defaultValue={draft.date.value ?? ''}
              min="0001-01-01" max="9999-12-31" required />
          </label>
          <label className="control-label"><span className="review-label">Amount (₹) <Confidence field={draft.amount} /></span>
            <input className="control" name="amount" type="number" defaultValue={draft.amount.value ?? ''}
              min="0.01" max="999999999999.99" step="0.01" required />
          </label>
          <label className="control-label"><span className="review-label">Tax (₹) <Confidence field={draft.tax} /></span>
            <input className="control" name="tax" type="number" defaultValue={draft.tax.value ?? ''}
              min="0" max="999999999999.99" step="0.01" />
          </label>
          <label className="control-label"><span className="review-label">Category <Confidence field={draft.category} /></span>
            <input className="control" name="category" placeholder="Uncategorized" value={suggestion.category}
              maxLength={100} onChange={(event) => suggestion.editCategory(event.target.value)} />
          </label>
          <label className="control-label">Direction
            <select className="control" name="direction" defaultValue={draft.direction ?? ''} required>
              <option value="">Select direction</option><option value="EXPENSE">Expense</option><option value="INCOME">Income</option>
            </select>
          </label>
          <label className="control-label">Payment mode
            <input className="control" name="paymentMode" defaultValue={draft.payment_mode ?? ''} maxLength={50} />
          </label>
          <label className="control-label">Note
            <input className="control" name="note" defaultValue={draft.note ?? ''} maxLength={1000} />
          </label>
        </fieldset>
        <section aria-label="Line items">
          <div className="section-heading">
            <h3>Line Items</h3>
            <button className="secondary-button" type="button" disabled={busy}
              onClick={() => setRows((current) => [...current,
                { itemName: '', quantity: '', unitPrice: '', totalPrice: '', category: '', confidence: 0 }])}>
              <Plus size={15} /> Add item
            </button>
          </div>
          <p className="small muted capture-tip">Fix misread names or prices, delete junk lines, or add a missing item before saving.</p>
          {rows.length === 0
            ? <p className="small muted capture-tip">No line items were extracted. Add any you want to keep.</p>
            : (
              <div className="table-scroll">
                <table className="data-table item-table">
                  <thead><tr><th>Item</th><th>Qty</th><th>Rate (₹)</th><th>Total (₹)</th><th>Category</th><th>Confidence</th><th><span className="sr-only">Actions</span></th></tr></thead>
                  <tbody>{rows.map((row, index) => {
                    const level = row.confidence > 0.85 ? 'high' : row.confidence >= 0.6 ? 'medium' : 'low'
                    return (
                      <tr key={index}>
                        <td><input className="control compact-control" aria-label={`Item name ${index + 1}`} value={row.itemName}
                          maxLength={255} disabled={busy} onChange={(event) => updateRow(index, { itemName: event.target.value })} /></td>
                        <td><input className="control compact-control" aria-label={`Quantity ${index + 1}`} type="number"
                          min="0.01" step="0.01" value={row.quantity} disabled={busy}
                          onChange={(event) => updateRow(index, { quantity: event.target.value })} /></td>
                        <td><input className="control compact-control" aria-label={`Rate ${index + 1}`} type="number"
                          min="0" step="0.01" value={row.unitPrice} disabled={busy}
                          onChange={(event) => updateRow(index, { unitPrice: event.target.value })} /></td>
                        <td><input className="control compact-control" aria-label={`Total price ${index + 1}`} type="number"
                          min="0.01" step="0.01" value={row.totalPrice} disabled={busy}
                          onChange={(event) => updateRow(index, { totalPrice: event.target.value })} /></td>
                        <td><input className="control compact-control" aria-label={`Category ${index + 1}`} value={row.category}
                          placeholder="Uncategorized" maxLength={100} disabled={busy}
                          onChange={(event) => updateRow(index, { category: event.target.value })} /></td>
                        <td>{row.confidence > 0
                          ? <span className={`confidence ${level}`}>{Math.round(row.confidence * 100)}%</span>
                          : <span className="confidence low">Manual</span>}</td>
                        <td><button className="icon-button" type="button" aria-label={`Remove item ${index + 1}`} disabled={busy}
                          onClick={() => setRows((current) => current.filter((_, rowIndex) => rowIndex !== index))}>
                          <Trash2 size={15} /></button></td>
                      </tr>
                    )
                  })}</tbody>
                </table>
              </div>
            )}
        </section>
        <div className="form-actions">
          <button className="secondary-button" type="button" disabled={busy || suggestion.busy} onClick={() => {
            if (form.current) suggestion.refresh(new FormData(form.current))
          }}><Sparkles size={16} /> {suggestion.busy ? 'Finding a category…' : 'Suggest category'}</button>
          {suggestion.prediction?.category && <>
            <span className="small muted" role="status">
              {suggestion.prediction.source === 'MERCHANT_RULE' ? 'Your merchant rule' : `Model · ${Math.round(suggestion.prediction.confidence * 100)}%`}
              {' · '}{suggestion.prediction.category}
            </span>
            {suggestion.category !== suggestion.prediction.category && <button className="secondary-button" type="button"
              disabled={busy} onClick={() => suggestion.editCategory(suggestion.prediction?.category ?? '')}>Use suggestion</button>}
          </>}
          {suggestion.prediction?.source === 'UNAVAILABLE' && <span className="small muted" role="status">No suggestion available.</span>}
        </div>
        {error && <p className="form-error" role="alert">{error}</p>}
        <div className="form-actions">
          <button className="primary-button" disabled={busy}><Check size={17} /> {busy ? 'Saving…' : 'Save reviewed transaction'}</button>
          <button type="button" className="secondary-button" onClick={onDiscard} disabled={busy}><X size={16} /> Discard draft</button>
        </div>
      </form>
    </section>
  )
}
