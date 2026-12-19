import { useCallback, useEffect, useRef, useState } from 'react'
import { useSession } from '../auth/session'
import { jsonOptions, readJson } from '../data/api'
import type { Draft } from '../capture/types'

type Signal = { merchant: string; note: string; paymentMode: string; direction: string }
type Prediction = { category: string | null; confidence: number; source: 'MODEL' | 'MERCHANT_RULE' | 'UNAVAILABLE' }

function signalFrom(fields: FormData): Signal {
  return {
    merchant: String(fields.get('merchant') ?? '').trim(),
    note: String(fields.get('note') ?? '').trim(),
    paymentMode: String(fields.get('paymentMode') ?? '').trim(),
    direction: String(fields.get('direction') ?? ''),
  }
}

export function useCategorySuggestion(draft: Draft) {
  const { apiFetch } = useSession()
  const [category, setCategory] = useState(draft.category.value ?? '')
  const edited = useRef(false)
  const pending = useRef<AbortController | null>(null)
  const [guess, setGuess] = useState<{ prediction: Prediction; signal: Signal } | null>(null)
  const [busy, setBusy] = useState(false)

  const predict = useCallback(async (signal: Signal) => {
    pending.current?.abort()
    if (!signal.merchant || !signal.direction) return
    const controller = new AbortController()
    pending.current = controller
    setGuess(null)
    setBusy(true)
    try {
      const prediction = await readJson<Prediction>(await apiFetch('/api/model/predict-category', {
        ...jsonOptions('POST', signal), signal: controller.signal,
      }))
      if (!controller.signal.aborted) {
        setGuess({ prediction, signal })
        if (!edited.current && prediction.category && prediction.confidence >= 0.65) {
          setCategory(prediction.category)
        }
      }
    } catch {
      if (!controller.signal.aborted) {
        setGuess({ signal, prediction: { category: null, confidence: 0, source: 'UNAVAILABLE' } })
      }
    } finally {
      if (!controller.signal.aborted) setBusy(false)
    }
  }, [apiFetch])

  useEffect(() => {
    if (!draft.category.value && draft.merchant.value && draft.direction) {
      void predict({
        merchant: draft.merchant.value.trim(), note: draft.note?.trim() ?? '',
        paymentMode: draft.payment_mode?.trim() ?? '', direction: draft.direction,
      })
    }
    return () => pending.current?.abort()
  }, [draft, predict])

  return {
    category,
    editCategory: (value: string) => { edited.current = true; setCategory(value) },
    prediction: guess?.prediction,
    busy,
    refresh: (fields: FormData) => {
      const signal = signalFrom(fields)
      if (signal.merchant && signal.direction) void predict(signal)
    },
    reviewed: (fields: FormData) => Boolean(guess?.prediction.category
      && JSON.stringify(guess.signal) === JSON.stringify(signalFrom(fields))),
  }
}
