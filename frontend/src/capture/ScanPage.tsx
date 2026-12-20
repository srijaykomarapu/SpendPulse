import { Camera, ImagePlus, RotateCcw, RotateCw, ScanLine, VideoOff } from 'lucide-react'
import { useEffect, useRef, useState } from 'react'
import { Link } from 'react-router-dom'
import { useSession } from '../auth/session'
import { readJson, useResource } from '../data/api'
import { framePhoto, photoJpeg, useCamera, useDetectionGuide } from './camera'
import { ReviewCard } from './ReviewCard'
import { uploadOptions, type BillScan } from './types'

const receiptLimit = 8 * 1024 * 1024
const isReceiptPdf = (file: File) => file.type === 'application/pdf' || /\.pdf$/i.test(file.name)

export function ScanPage() {
  const { apiFetch } = useSession()
  const camera = useCamera()
  const capabilities = useResource<{ liveDetection: boolean }>('/api/capture/capabilities')
  const liveDetection = capabilities.status === 'ready' && capabilities.data.liveDetection
  const [guideOn, setGuideOn] = useState(true)
  const [file, setFile] = useState<File | null>(null)
  const [rotation, setRotation] = useState(0)
  const [original, setOriginal] = useState('')
  const [cropPreview, setCropPreview] = useState('')
  const [scan, setScan] = useState<BillScan | null>(null)
  const [working, setWorking] = useState(false)
  const [notice, setNotice] = useState('')
  const [error, setError] = useState('')
  const mounted = useRef(false)
  const analysis = useRef<AbortController | null>(null)
  const guide = useDetectionGuide(camera.video, liveDetection && guideOn && camera.ready && !working)
  const pdf = file !== null && isReceiptPdf(file)

  useEffect(() => {
    mounted.current = true
    return () => {
      mounted.current = false
      analysis.current?.abort()
    }
  }, [])

  useEffect(() => {
    if (!file || pdf) {
      setOriginal('')
      return
    }
    const url = URL.createObjectURL(file)
    setOriginal(url)
    return () => URL.revokeObjectURL(url)
  }, [file, pdf])

  function reset() {
    analysis.current?.abort()
    analysis.current = null
    setNotice('')
    setError('')
    setScan(null)
    setCropPreview('')
    setFile(null)
    setRotation(0)
    setWorking(false)
  }

  async function readReceipt(receiptFile: File, quarterTurns = 0) {
    if (!receiptFile.size || receiptFile.size > receiptLimit) {
      setError('Choose a nonempty receipt photo or PDF of at most 8 MB.')
      setWorking(false)
      return
    }
    camera.stop()
    reset()
    const controller = new AbortController()
    analysis.current = controller
    setWorking(true)
    setFile(receiptFile)
    setRotation(quarterTurns)
    try {
      const upload = quarterTurns
        ? await photoJpeg(receiptFile, 2400, 0.92, quarterTurns)
        : receiptFile
      if (controller.signal.aborted) return
      if (liveDetection && !isReceiptPdf(receiptFile)) {
        try {
          const thumbnail = await photoJpeg(upload, 640, 0.82)
          const signal = AbortSignal.any([controller.signal, AbortSignal.timeout(5000)])
          const result = await readJson<{ preview: string | null }>(await apiFetch(
            '/api/capture/detect-bill', uploadOptions(thumbnail, true, signal),
          ))
          if (!controller.signal.aborted && result.preview) setCropPreview(result.preview)
        } catch {
          // The full scan can still return a preview and OCR if the live detector is unavailable.
        }
      }
      if (controller.signal.aborted) return
      const result = await readJson<BillScan>(await apiFetch('/api/capture/scan-bill',
        uploadOptions(upload, undefined, controller.signal)))
      if (!controller.signal.aborted) setScan(result)
    } catch (failure) {
      if (!controller.signal.aborted) setError(failure instanceof Error ? failure.message : 'Could not scan the receipt.')
    } finally {
      if (!controller.signal.aborted) setWorking(false)
    }
  }

  async function takePhoto() {
    const video = camera.video.current
    if (!video || working) return
    setWorking(true)
    try {
      const captured = await framePhoto(video, 2000, 0.92)
      if (mounted.current) await readReceipt(new File([captured], 'Camera receipt.jpg', { type: 'image/jpeg' }))
    } catch (failure) {
      if (mounted.current) {
        setError(failure instanceof Error ? failure.message : 'Could not capture a photo.')
        setWorking(false)
      }
    }
  }

  function finish(saved: boolean) {
    reset()
    setNotice(saved ? 'Receipt transaction saved.' : 'Draft discarded.')
  }

  const box = guide?.box
  const receipt = file && (pdf || /^(?:image\/jpeg|image\/png|image\/webp)$/.test(file.type)) ? {
    filename: file.name.replace(/[/\\\u0000-\u001f]/g, '_').slice(0, 255),
    mediaType: pdf ? 'application/pdf' : file.type,
  } : undefined

  return (
    <>
      <div className="page-heading">
        <div><span className="eyebrow">SMART CAPTURE</span><h1 className="page-title">Scan from Camera</h1>
          <p className="muted">Capture a paper bill, check the extracted fields, then save it as a transaction.</p></div>
        <Link className="text-link" to="/inbox">Open Smart Capture Inbox</Link>
      </div>
      {notice && <p className="panel section-panel" role="status">{notice}</p>}
      <section className="panel section-panel">
        <div className="section-heading">
          <h2 className="capture-title"><ScanLine size={20} /> Receipt capture</h2>
          {liveDetection && <label className="guide-toggle"><input type="checkbox" checked={guideOn}
            onChange={(event) => setGuideOn(event.target.checked)} /> Live detection guide</label>}
        </div>
        {camera.stream ? (
          <div className="camera-stage" style={{ aspectRatio: camera.ratio, width: `min(100%, ${62 * camera.ratio}vh)` }}>
            <video ref={camera.video} autoPlay muted playsInline aria-label="Live camera preview" />
            {liveDetection && guideOn && (
              <svg className="guide-overlay" viewBox="0 0 1 1" preserveAspectRatio="none" aria-hidden="true">
                {box ? <rect className="guide-box found" x={box.x1} y={box.y1}
                  width={box.x2 - box.x1} height={box.y2 - box.y1} vectorEffect="non-scaling-stroke" />
                  : <rect className="guide-box aiming" x=".16" y=".12" width=".68" height=".76" vectorEffect="non-scaling-stroke" />}
              </svg>
            )}
          </div>
        ) : (
          <div className="camera-idle">
            <span className="metric-icon"><Camera size={20} /></span>
            <strong>Ready to scan a bill</strong>
            <p className="small muted">Start your camera or upload a JPEG, PNG, WebP, or PDF receipt.</p>
          </div>
        )}
        <div className="form-actions capture-actions">
          {camera.stream
            ? <>
              <button className="primary-button" onClick={takePhoto} disabled={!camera.ready || working}><Camera size={17} /> Capture bill</button>
              <button className="secondary-button" onClick={camera.stop} disabled={working}><VideoOff size={17} /> Stop camera</button>
            </>
            : <button className="primary-button" disabled={camera.opening || working || !!scan} onClick={camera.start}>
              <Camera size={17} /> {camera.opening ? 'Opening camera…' : 'Start camera'}
            </button>}
          <label className={`secondary-button file-button ${working || !!scan ? 'disabled' : ''}`}>
            <ImagePlus size={17} /> Upload Receipt
            <input className="sr-only" type="file" accept="image/jpeg,image/png,image/webp,application/pdf,.pdf" disabled={working || !!scan}
              onChange={(event) => { const chosen = event.target.files?.[0]; if (chosen) void readReceipt(chosen); event.target.value = '' }} />
          </label>
        </div>
        <p className="small muted capture-tip" role="status">
          {liveDetection
            ? (guide ? `${guide.message}${box ? ` · ${Math.round(box.confidence * 100)}%` : ''}`
              : 'With the live guide on, periodic frames are sent to the receipt detector while the camera is running.')
            : 'Center the entire receipt. SpendPulse checks photo orientation, and you can rotate and rescan if needed.'}
        </p>
        {!file && camera.error && <p className="form-error" role="alert">{camera.error}</p>}
        {error && <p className="form-error" role="alert">{error}</p>}
      </section>
      {file && (
        <section className="panel section-panel" aria-label="Receipt preview">
          <div className="section-heading"><h2>Receipt preview</h2>
            {working && <button className="secondary-button" onClick={reset}>Cancel analysis</button>}
            {!working && !scan && <button className="secondary-button" onClick={() => readReceipt(file, rotation)}>Retry analysis</button>}
          </div>
          {!pdf && !working && (
            <div className="form-actions capture-actions">
              <button className="secondary-button" onClick={() => readReceipt(file, (rotation + 3) % 4)}>
                <RotateCcw size={16} /> Rotate left &amp; rescan
              </button>
              <button className="secondary-button" onClick={() => readReceipt(file, (rotation + 1) % 4)}>
                <RotateCw size={16} /> Rotate right &amp; rescan
              </button>
            </div>
          )}
          <div className="receipt-previews">
            <figure><figcaption>Original</figcaption>
              {pdf ? <p className="small muted">{file.name}</p> : original && <img src={original} alt="Original receipt" />}
            </figure>
            <figure><figcaption>{pdf ? 'Scanned first page' : liveDetection ? 'Auto-cropped / Enhanced' : 'Enhanced full image'}</figcaption>
              {(scan?.preview || cropPreview) && <img src={scan?.preview || cropPreview} alt="Enhanced receipt" />}
              {working && <p className="small muted" role="status">
                {!pdf && liveDetection && !cropPreview ? 'Preparing receipt crop…' : 'Reading text…'}
              </p>}
              {!working && !scan && !cropPreview && <p className="small muted">Preview unavailable.</p>}
            </figure>
          </div>
          {scan && <p className="small muted capture-tip">
            {scan.engine === 'PDF text' ? 'Read from PDF text' : `OCR: ${scan.engine}`}
            {scan.box ? ` · YOLO detection ${Math.round(scan.box.confidence * 100)}%` : ''}
          </p>}
          {scan?.warnings.map((warning) => <p className="small muted" key={warning}>{warning}</p>)}
        </section>
      )}
      {scan && <ReviewCard draft={scan.draft} source="RECEIPT" receipt={receipt} items={scan.items ?? []}
        onSaved={() => finish(true)} onDiscard={() => finish(false)} />}
    </>
  )
}
