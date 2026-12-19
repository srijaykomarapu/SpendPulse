export type FieldValue = { value: string | null; confidence: number }

export type Draft = {
  merchant: FieldValue
  date: FieldValue
  amount: FieldValue
  tax: FieldValue
  category: FieldValue
  direction: 'EXPENSE' | 'INCOME' | null
  payment_mode: string | null
  note: string | null
}

export type ReceiptBox = {
  x1: number; y1: number; x2: number; y2: number; confidence: number
}

export type ReceiptItem = {
  item_name: string
  quantity: number | null
  unit_price: number | null
  total_price: number
  category: string | null
  confidence: number
}

export type BillScan = {
  draft: Draft
  box: ReceiptBox | null
  preview: string
  engine: string
  warnings: string[]
  merchant: string | null
  normalized_merchant: string | null
  date: string | null
  amount: string | null
  tax: string | null
  confidence: number
  items: ReceiptItem[]
}

export type CaptureSource = 'RECEIPT' | 'PDF' | 'CSV' | 'UPI'

export type ReceiptMetadata = { filename: string; mediaType: string }

export function uploadOptions(file: Blob, preview?: boolean, signal?: AbortSignal): RequestInit {
  const body = new FormData()
  body.set('file', file)
  if (preview !== undefined) body.set('preview', String(preview))
  return { method: 'POST', body, signal }
}

export const mappedField = (value: string | number | null): FieldValue => value === null
  ? { value: null, confidence: 0 }
  : { value: String(value), confidence: 1 }
