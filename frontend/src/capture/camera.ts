import { useEffect, useRef, useState, type RefObject } from 'react'
import { useSession } from '../auth/session'
import { readJson } from '../data/api'
import { uploadOptions, type ReceiptBox } from './types'

export async function framePhoto(video: HTMLVideoElement, maximum: number, quality: number): Promise<Blob> {
  if (video.readyState < HTMLMediaElement.HAVE_CURRENT_DATA || !video.videoWidth || !video.videoHeight) {
    throw new Error('The camera is still opening.')
  }
  return renderJpeg(video, video.videoWidth, video.videoHeight, maximum, quality)
}

export async function photoJpeg(photo: Blob, maximum: number, quality: number, quarterTurns = 0): Promise<Blob> {
  const bitmap = await createImageBitmap(photo)
  try {
    return await renderJpeg(bitmap, bitmap.width, bitmap.height, maximum, quality, quarterTurns)
  } finally {
    bitmap.close()
  }
}

function renderJpeg(source: CanvasImageSource, width: number, height: number, maximum: number, quality: number, quarterTurns = 0) {
  const scale = Math.min(1, maximum / Math.max(width, height))
  const scaledWidth = Math.max(1, Math.round(width * scale))
  const scaledHeight = Math.max(1, Math.round(height * scale))
  const swapDimensions = quarterTurns % 2 === 1
  const canvas = document.createElement('canvas')
  canvas.width = swapDimensions ? scaledHeight : scaledWidth
  canvas.height = swapDimensions ? scaledWidth : scaledHeight
  const context = canvas.getContext('2d')
  if (!context) throw new Error('The browser could not capture a frame.')
  context.translate(canvas.width / 2, canvas.height / 2)
  context.rotate(quarterTurns * Math.PI / 2)
  context.drawImage(source, -scaledWidth / 2, -scaledHeight / 2, scaledWidth, scaledHeight)
  return new Promise<Blob>((resolve, reject) => canvas.toBlob(
    (blob) => blob ? resolve(blob) : reject(new Error('The camera frame could not be saved.')), 'image/jpeg', quality,
  ))
}

export function useCamera() {
  const video = useRef<HTMLVideoElement>(null)
  const currentStream = useRef<MediaStream | null>(null)
  const generation = useRef(0)
  const [stream, setStream] = useState<MediaStream | null>(null)
  const [opening, setOpening] = useState(false)
  const [error, setError] = useState('')
  const [ratio, setRatio] = useState(4 / 3)
  const [ready, setReady] = useState(false)

  useEffect(() => () => {
    generation.current++
    currentStream.current?.getTracks().forEach((track) => track.stop())
  }, [])

  useEffect(() => {
    if (!video.current || !stream) return
    const element = video.current
    element.srcObject = stream
    function updateFrame() {
      if (!element.videoWidth || !element.videoHeight) return
      setRatio(element.videoWidth / element.videoHeight)
      setReady(element.readyState >= HTMLMediaElement.HAVE_CURRENT_DATA)
    }
    function ended() {
      setError('The camera stream ended. Restart the camera or upload a photo.')
      stop()
    }
    element.addEventListener('loadeddata', updateFrame)
    element.addEventListener('resize', updateFrame)
    for (const track of stream.getVideoTracks()) track.addEventListener('ended', ended)
    return () => {
      for (const track of stream.getVideoTracks()) track.removeEventListener('ended', ended)
      element.removeEventListener('loadeddata', updateFrame)
      element.removeEventListener('resize', updateFrame)
      element.srcObject = null
    }
  }, [stream])

  async function start() {
    setError('')
    if (!navigator.mediaDevices?.getUserMedia) {
      setError('Camera access needs HTTPS or localhost. You can still upload a photo.')
      return
    }
    const request = ++generation.current
    setOpening(true)
    try {
      const next = await navigator.mediaDevices.getUserMedia({
        video: { facingMode: { ideal: 'environment' }, width: { ideal: 1600 }, height: { ideal: 1200 } },
        audio: false,
      })
      if (request !== generation.current) {
        next.getTracks().forEach((track) => track.stop())
        return
      }
      currentStream.current = next
      setStream(next)
    } catch (failure) {
      if (request === generation.current) {
        setError(failure instanceof DOMException && failure.name === 'NotAllowedError'
          ? 'Camera permission was denied. Allow access in your browser or upload a photo.'
          : 'Could not open a camera. You can upload a photo instead.')
      }
    } finally {
      if (request === generation.current) setOpening(false)
    }
  }

  function stop() {
    generation.current++
    currentStream.current?.getTracks().forEach((track) => track.stop())
    currentStream.current = null
    setStream(null)
    setReady(false)
    setOpening(false)
  }

  return { video, stream, ready, opening, error, ratio, start, stop }
}

export function useDetectionGuide(video: RefObject<HTMLVideoElement | null>, enabled: boolean) {
  const { apiFetch } = useSession()
  const [result, setResult] = useState<{ box: ReceiptBox | null; message: string } | null>(null)

  useEffect(() => {
    if (!enabled) return
    const controller = new AbortController()
    let next: number
    setResult(null)

    async function detect() {
      const element = video.current
      if (!element || controller.signal.aborted) return
      let interval = 850
      try {
        const frame = await framePhoto(element, 640, 0.75)
        if (controller.signal.aborted) return
        const result = await readJson<{ box: ReceiptBox | null }>(
          await apiFetch('/api/capture/detect-bill', uploadOptions(frame, false, controller.signal)),
        )
        if (!controller.signal.aborted) {
          setResult({ box: result.box, message: result.box ? 'Receipt detected' : 'Point the camera at a receipt.' })
        }
      } catch {
        if (!controller.signal.aborted) setResult({ box: null, message: 'Live detector unavailable. Capture still works.' })
        interval = 3000
      }
      if (!controller.signal.aborted) next = window.setTimeout(detect, interval)
    }

    void detect()
    return () => {
      controller.abort()
      window.clearTimeout(next)
    }
  }, [apiFetch, enabled, video])

  return enabled ? result : null
}
