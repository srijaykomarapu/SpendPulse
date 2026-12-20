import { FileText, ListChecks, Smartphone, Upload } from 'lucide-react'
import { useRef, useState, type FormEvent } from 'react'
import { Link } from 'react-router-dom'
import { useSession } from '../auth/session'
import { jsonOptions, readJson } from '../data/api'
import { CsvImport, type CsvReview } from '../transactions/CsvImport'
import { ReviewCard } from './ReviewCard'
import { mappedField, uploadOptions, type CaptureSource, type Draft } from './types'

type QueueItem = { id: number; source: CaptureSource; draft: Draft }
type StatementResult = { drafts: Draft[]; warnings: string[] }

export function InboxPage() {
  const { apiFetch } = useSession()
  const [queue, setQueue] = useState<QueueItem[]>([])
  const [text, setText] = useState('')
  const [upiBusy, setUpiBusy] = useState(false)
  const [pdfBusy, setPdfBusy] = useState(false)
  const [upiError, setUpiError] = useState('')
  const [pdfError, setPdfError] = useState('')
  const [warnings, setWarnings] = useState<string[]>([])
  const [notice, setNotice] = useState('')
  const nextId = useRef(0)
  const current = queue[0]

  function enqueue(source: CaptureSource, drafts: Draft[]) {
    const items = drafts.map((draft) => ({ id: ++nextId.current, source, draft }))
    setQueue((pending) => [...pending, ...items])
    setNotice(items.length ? `${items.length} ${items.length === 1 ? 'draft added' : 'drafts added'} to review.` : 'No transactions were added.')
  }

  async function readPdf(file: File | undefined) {
    if (!file || pdfBusy) return
    setWarnings([])
    setPdfError('')
    if (file.size > 8 * 1024 * 1024 || !file.name.toLowerCase().endsWith('.pdf')) {
      setPdfError('Choose a PDF statement of 8 MB or less.')
      return
    }
    setPdfBusy(true)
    try {
      const result = await readJson<StatementResult>(await apiFetch('/api/capture/parse-statement', uploadOptions(file)))
      setWarnings(result.warnings)
      enqueue('PDF', result.drafts)
    } catch (failure) {
      setPdfError(failure instanceof Error ? failure.message : 'Could not read this PDF statement.')
    } finally {
      setPdfBusy(false)
    }
  }

  async function readUpi(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    setUpiError('')
    setUpiBusy(true)
    try {
      const draft = await readJson<Draft>(await apiFetch('/api/capture/parse-upi', jsonOptions('POST', { text: text.trim() })))
      enqueue('UPI', [draft])
      setText('')
    } catch (failure) {
      setUpiError(failure instanceof Error ? failure.message : 'Could not read this UPI description.')
    } finally {
      setUpiBusy(false)
    }
  }

  function queueCsv(result: CsvReview) {
    setWarnings([
      ...result.errors.map((entry) => `CSV record ${entry.record}: ${entry.message}`),
      ...(result.invalidRows > result.errors.length ? [`${result.invalidRows} CSV records could not be read.`] : []),
    ])
    enqueue('CSV', result.items.map((item) => ({
      merchant: mappedField(item.merchant), date: mappedField(item.date), amount: mappedField(item.amount),
      tax: mappedField(item.tax), category: mappedField(item.category), direction: item.direction,
      payment_mode: item.paymentMode, note: item.note,
    })))
  }

  function finish(id: number, saved: boolean) {
    setQueue((pending) => pending.filter((item) => item.id !== id))
    setNotice(saved ? 'Reviewed transaction saved.' : 'Draft discarded.')
  }

  return (
    <>
      <div className="page-heading">
        <div><span className="eyebrow">SMART CAPTURE</span><h1 className="page-title">Smart Capture Inbox</h1>
          <p className="muted">Import statements or paste a UPI description. Drafts stay on this page until you save them.</p></div>
        <Link className="text-link" to="/scan">Scan from Camera</Link>
      </div>
      <div className="capture-grid">
        <section className="panel section-panel">
          <h2 className="capture-title"><FileText size={19} /> PDF statement</h2>
          <p className="small muted">Up to 10 pages. Supports signed amounts, DR/CR, and separate debit and credit columns.</p>
          <p className="small muted">For an individual bill or invoice PDF, use <Link className="text-link" to="/scan">Receipt capture</Link>.</p>
          <label className="drop-zone control-label csv-picker" onDragOver={(event) => event.preventDefault()}
            onDrop={(event) => { event.preventDefault(); void readPdf(event.dataTransfer.files[0]) }}>
            <span className="capture-title"><Upload size={17} /> Drop a PDF here or choose a file</span>
            <input className="control" type="file" accept=".pdf,application/pdf" disabled={pdfBusy}
              onChange={(event) => { void readPdf(event.target.files?.[0]); event.target.value = '' }} />
          </label>
          {pdfBusy && <p className="small muted" role="status">Reading statement…</p>}
          {pdfError && <p className="form-error" role="alert">{pdfError}</p>}
        </section>
        <section className="panel section-panel">
          <h2 className="capture-title"><Smartphone size={19} /> Quick-Paste UPI</h2>
          <form className="statement-form" onSubmit={readUpi}>
            <label className="control-label">UPI description or payment link
              <textarea className="control" rows={2} required maxLength={2048} value={text} disabled={upiBusy}
                placeholder="UPI/DR/123456/Example Store/store@upi/250.00"
                onChange={(event) => setText(event.target.value)} />
            </label>
            <div><button className="primary-button" disabled={upiBusy || !text.trim()}>{upiBusy ? 'Parsing…' : 'Parse for review'}</button></div>
          </form>
          {upiError && <p className="form-error" role="alert">{upiError}</p>}
        </section>
      </div>
      <CsvImport onReviewed={queueCsv} />
      <section className="panel section-panel">
        <div className="section-heading"><h2 className="capture-title"><ListChecks size={19} /> Review queue</h2>
          <span className="direction-tag">{queue.length} pending</span></div>
        {notice && <p className="small capture-tip" role="status">{notice}</p>}
        {!current && <p className="small muted capture-tip">No pending drafts. Add a statement or UPI description to get started.</p>}
        {warnings.length > 0 && <ul className="import-result capture-warnings" aria-label="Import warnings">
          {warnings.map((warning, index) => <li key={index}>{warning}</li>)}
        </ul>}
      </section>
      {current && <ReviewCard key={current.id} source={current.source} draft={current.draft}
        onSaved={() => finish(current.id, true)} onDiscard={() => finish(current.id, false)} />}
    </>
  )
}
