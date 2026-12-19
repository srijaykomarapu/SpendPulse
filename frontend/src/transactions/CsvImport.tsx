import { FileSpreadsheet } from 'lucide-react'
import { useState, type ChangeEvent, type FormEvent } from 'react'
import { useSession } from '../auth/session'
import { readJson } from '../data/api'

type Column = { key: string; name: string; aliases: string[]; required?: boolean }

const requiredFields: Column[] = [
  { key: 'date', name: 'Transaction date', required: true, aliases: ['date', 'transactiondate', 'valuedate'] },
  { key: 'merchant', name: 'Merchant', required: true, aliases: ['merchant', 'payee', 'description', 'narration', 'note'] },
]
const singleAmountFields: Column[] = [
  { key: 'amount', name: 'Amount', required: true, aliases: ['amount', 'amountinr', 'transactionamount'] },
  { key: 'direction', name: 'Direction', aliases: ['direction', 'incomeexpense', 'transactiontype', 'type', 'drcr'] },
]
const splitAmountFields: Column[] = [
  { key: 'debit', name: 'Debit', required: true, aliases: ['debit', 'debitamount', 'withdrawal', 'withdrawalamt'] },
  { key: 'credit', name: 'Credit', required: true, aliases: ['credit', 'creditamount', 'deposit', 'depositamt'] },
]
const optionalFields: Column[] = [
  { key: 'category', name: 'Category', aliases: ['category'] },
  { key: 'note', name: 'Note', aliases: ['note', 'remarks', 'memo'] },
  { key: 'paymentMode', name: 'Payment mode', aliases: ['mode', 'paymentmode', 'paymentmethod'] },
]

type Preview = { file: File; headers: string[] }
type ImportResult = {
  imported: number; duplicates: number; invalidRows: number; errors: { record: number; message: string }[]
}

export type CsvReview = {
  items: {
    date: string; merchant: string; amount: number; direction: 'EXPENSE' | 'INCOME'
    category: string | null; note: string | null; paymentMode: string | null; tax: number | null
  }[]
  invalidRows: number; errors: { record: number; message: string }[]
}

function defaultColumn(headers: string[], aliases: string[]) {
  for (const alias of aliases) {
    const column = headers.find((name) => name.toLowerCase().replace(/[^a-z0-9]/g, '') === alias)
    if (column) return column
  }
  return ''
}

export function CsvImport(props: { onImported: () => void } | { onReviewed: (result: CsvReview) => void }) {
  const { apiFetch } = useSession()
  const [preview, setPreview] = useState<Preview | null>(null)
  const [direction, setDirection] = useState('')
  const [splitAmounts, setSplitAmounts] = useState(false)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const [result, setResult] = useState<ImportResult | null>(null)
  const forReview = 'onReviewed' in props

  async function selectFile(file: File | undefined) {
    setError('')
    setResult(null)
    setPreview(null)
    if (!file) return
    if (file.size > 2 * 1024 * 1024) {
      setError('Choose a CSV file of 2 MB or less.')
      return
    }
    setBusy(true)
    try {
      const body = new FormData()
      body.set('file', file)
      const parsed = await readJson<{ headers: string[] }>(await apiFetch('/api/transactions/csv/preview', { method: 'POST', body }))
      setDirection(defaultColumn(parsed.headers, singleAmountFields[1].aliases))
      setSplitAmounts(!defaultColumn(parsed.headers, singleAmountFields[0].aliases) &&
        splitAmountFields.every((field) => defaultColumn(parsed.headers, field.aliases)))
      setPreview({ file, headers: parsed.headers })
    } catch (failure) {
      setError(failure instanceof Error ? failure.message : 'Unable to read the CSV header.')
    } finally {
      setBusy(false)
    }
  }

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (!preview) return
    const mapped = new FormData(event.currentTarget)
    const mapping = Object.fromEntries([...mapped].map(([key, value]) => [key, value || null]))
    const body = new FormData()
    body.set('file', preview.file)
    body.set('mapping', new Blob([JSON.stringify(mapping)], { type: 'application/json' }))
    setError('')
    setResult(null)
    setBusy(true)
    try {
      if ('onReviewed' in props) {
        const reviewed = await readJson<CsvReview>(await apiFetch('/api/transactions/csv/review', { method: 'POST', body }))
        props.onReviewed(reviewed)
        setPreview(null)
      } else {
        const imported = await readJson<ImportResult>(await apiFetch('/api/transactions/csv/import', { method: 'POST', body }))
        setResult(imported)
        if (imported.imported > 0) props.onImported()
      }
    } catch (failure) {
      setError(failure instanceof Error ? failure.message : 'Unable to import the statement.')
    } finally {
      setBusy(false)
    }
  }

  return (
    <details className="panel section-panel csv-panel">
      <summary><FileSpreadsheet size={18} /> {forReview ? 'Review CSV statement' : 'Import CSV statement'}</summary>
      <p className="small muted">Choose a UTF-8 comma-separated file with headers, up to 2 MB and 5,000 data records.</p>
      <label className={`control-label csv-picker ${forReview ? 'drop-zone' : ''}`}
        onDragOver={forReview ? (event) => event.preventDefault() : undefined}
        onDrop={forReview ? (event) => {
          event.preventDefault()
          if (!busy) void selectFile(event.dataTransfer.files[0])
        } : undefined}>{forReview ? 'Drop a CSV here or choose a file' : 'CSV file'}
        <input className="control" type="file" accept=".csv,text/csv" disabled={busy}
          onChange={(event) => { void selectFile(event.target.files?.[0]); event.target.value = '' }} />
      </label>
      {preview && (
        <form className="statement-form" onSubmit={submit} aria-label="CSV column mapping">
          <p className="small"><strong>{preview.file.name}</strong> · Match the columns in your statement</p>
          <fieldset className="form-grid" disabled={busy}>
            <label className="control-label">Amount layout
              <select className="control" value={splitAmounts ? 'split' : 'single'}
                onChange={(event) => setSplitAmounts(event.target.value === 'split')}>
                <option value="single">Single amount column</option><option value="split">Separate debit and credit</option>
              </select>
            </label>
            {[...requiredFields, ...(splitAmounts ? splitAmountFields : singleAmountFields), ...optionalFields].map((field) => (
              <label className="control-label" key={field.key}>{field.name} column{field.required ? '' : ' (optional)'}
                <select className="control" name={field.key} required={field.required}
                  {...(field.key === 'direction'
                    ? { value: direction, onChange: (event: ChangeEvent<HTMLSelectElement>) => setDirection(event.target.value) }
                    : { defaultValue: defaultColumn(preview.headers, field.aliases) })}>
                  <option value="">{field.required ? 'Choose a column' : 'Not mapped'}</option>
                  {preview.headers.map((header) => <option key={header}>{header}</option>)}
                </select>
              </label>
            ))}
            <label className="control-label">Date format
              <select className="control" name="dateFormat">
                <option value="ISO">YYYY-MM-DD</option><option value="DAY_SLASH">DD/MM/YYYY</option>
                <option value="DAY_DASH">DD-MM-YYYY</option><option value="MONTH_SLASH">MM/DD/YYYY</option>
              </select>
            </label>
            {!splitAmounts && !direction && (
              <label className="control-label">Amount interpretation
                <select className="control" name="amountMode" defaultValue="" required>
                  <option value="">Choose how to interpret amounts</option>
                  <option value="ALL_EXPENSES">All rows are expenses</option><option value="ALL_INCOME">All rows are income</option>
                  <option value="NEGATIVE_IS_EXPENSE">Negative = expense, positive = income</option>
                  <option value="POSITIVE_IS_EXPENSE">Positive = expense, negative = income</option>
                </select>
              </label>
            )}
          </fieldset>
          <div><button className="primary-button" disabled={busy}>
            {busy ? 'Working…' : forReview ? 'Add to review queue' : 'Import transactions'}
          </button></div>
        </form>
      )}
      {busy && !preview && <p role="status" className="small muted">Reading columns…</p>}
      {error && <p className="form-error" role="alert">{error}</p>}
      {result && (
        <div className="import-result">
          <p role="status"><strong>{result.imported} imported</strong> · {result.duplicates} duplicates · {result.invalidRows} invalid</p>
          {result.errors.length > 0 && <ul>{result.errors.map((item) => (
            <li key={item.record}>CSV record {item.record}: {item.message}</li>
          ))}</ul>}
          {result.invalidRows > result.errors.length && <p>Showing the first {result.errors.length} invalid records.</p>}
        </div>
      )}
    </details>
  )
}
