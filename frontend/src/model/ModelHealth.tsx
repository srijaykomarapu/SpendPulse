import { Activity, Camera, RefreshCw } from 'lucide-react'
import { lazy, Suspense, useState } from 'react'
import { useSession } from '../auth/session'
import { readJson, useResource } from '../data/api'

const F1Chart = lazy(() => import('./F1Chart').then((module) => ({ default: module.F1Chart })))

type Version = { version: number; macroF1: number; correctionCount: number; promoted: boolean }
type Detector = {
  dataset: string
  base: string
  split: string
  images: number | null
  map50: number
  map50_95: number
  precision: number
  recall: number
}
type Health = {
  activeVersion: number
  correctionCount: number
  holdoutRows: number | null
  categories: string[]
  versions: Version[]
  available: boolean
  detector: Detector | null
  retrainingEnabled: boolean
}
type Retrain = {
  candidateVersion: number; previousMacroF1: number; macroF1: number; trainedCount: number; promoted: boolean
}
const score = (value: number) => (value * 100).toFixed(2) + '%'

export function ModelHealth() {
  const { apiFetch } = useSession()
  const [revision, setRevision] = useState(0)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const [validation, setValidation] = useState<Retrain | null>(null)
  const status = useResource<Health>('/api/model', revision)
  const health = status.status === 'ready' ? status.data : null
  const active = health?.versions.find((version) => version.version === health.activeVersion)

  async function retrain() {
    setBusy(true)
    setError('')
    setValidation(null)
    try {
      setValidation(await readJson<Retrain>(await apiFetch('/api/model/retrain', { method: 'POST' })))
      setRevision((previous) => previous + 1)
    } catch (failure) {
      setError(failure instanceof Error ? failure.message : 'Could not validate the category model.')
    } finally {
      setBusy(false)
    }
  }

  return <>
    <div className="page-heading">
      <div><span className="eyebrow">MODEL HEALTH</span><h1 className="page-title">Insights &amp; Model Health</h1>
        <p className="muted">See the active categorizer and track category corrections.</p></div>
      {health?.retrainingEnabled && <button className="primary-button" onClick={retrain} disabled={busy || !health.available || !health.correctionCount}>
        <RefreshCw size={17} /> {busy ? 'Validating…' : 'Retrain & Validate'}
      </button>}
    </div>
    {status.status === 'loading' && <p role="status" className="panel section-panel">Loading model status…</p>}
    {status.status === 'error' && <p role="alert" className="panel section-panel form-error">{status.message}</p>}
    {health && <>
      <div className="metric-grid monthly-metrics">
        <section className="panel metric"><h2>Active categorizer</h2><p>{active ? `v${active.version}` : '—'}</p></section>
        <section className="panel metric"><h2>Holdout macro-F1</h2><p>{active ? score(active.macroF1) : '—'}</p></section>
        <section className="panel metric"><h2>Your corrections</h2><p>{health.correctionCount}</p></section>
      </div>
      <section className="panel section-panel">
        <h2 className="capture-title"><Activity size={18} /> {health.retrainingEnabled ? 'Validation history' : 'Baseline model'}</h2>
        <p className="small muted">
          {health.holdoutRows && `Fixed holdout: ${health.holdoutRows} transactions. `}
          Merchant rules take effect immediately.{' '}
          {health.retrainingEnabled
            ? 'Retraining promotes a candidate only if it improves macro-F1.'
            : 'This deployment uses the baseline model without personal retraining.'}
        </p>
        {!health.available && <p className="small form-error capture-tip">The category service is currently unavailable.</p>}
        {health.retrainingEnabled && health.correctionCount === 0
          && <p className="small muted capture-tip">Correct a transaction category to enable retraining.</p>}
        {health.versions.length > 1 && (
          <Suspense fallback={<p className="small muted capture-tip" role="status">Loading F1 chart…</p>}>
            <F1Chart versions={health.versions} />
          </Suspense>
        )}
        {health.versions.length > 0 && <div className="table-scroll">
          <table className="data-table"><thead><tr><th>Version</th><th>Macro-F1</th><th>Training corrections</th><th>Status</th></tr></thead>
            <tbody>{[...health.versions].reverse().map((version) => (
              <tr key={version.version}><th scope="row">v{version.version}</th><td>{score(version.macroF1)}</td>
                <td>{version.correctionCount}</td><td>{version.version === health.activeVersion ? 'Active' : version.promoted ? 'Previously active' : 'Not promoted'}</td></tr>
            ))}</tbody>
          </table>
        </div>}
      </section>
    </>}
    {health?.detector && (
      <section className="panel section-panel">
        <h2 className="capture-title"><Camera size={18} /> Camera bill detector · YOLO validation</h2>
        <p className="small muted detector-desc">
          Base checkpoint {health.detector.base}; held-out {health.detector.split} split
          {health.detector.images !== null && <> ({health.detector.images} images)</>}. Source: {health.detector.dataset}.
        </p>
        <div className="metric-grid">
          <section className="panel metric"><h2>mAP50</h2><p>{score(health.detector.map50)}</p></section>
          <section className="panel metric"><h2>mAP50–95</h2><p>{score(health.detector.map50_95)}</p></section>
          <section className="panel metric"><h2>Precision</h2><p>{score(health.detector.precision)}</p></section>
          <section className="panel metric"><h2>Recall</h2><p>{score(health.detector.recall)}</p></section>
        </div>
      </section>
    )}
    {health?.retrainingEnabled && !health.detector && (
      <p className="panel section-panel small muted" role="status">Camera detector validation metrics are unavailable. The OCR review flow still works on full images.</p>
    )}
    {error && <p role="alert" className="panel section-panel form-error">{error}</p>}
    {validation && <p role="status" className="panel section-panel">
      Candidate v{validation.candidateVersion} scored <strong>{score(validation.macroF1)}</strong> against the active model’s
      {' '}{score(validation.previousMacroF1)}. {validation.promoted ? 'The candidate is now active.' : 'The current model remains active.'}
      {' '}{validation.trainedCount} corrections matched categories in the training dataset.
    </p>}
  </>
}
