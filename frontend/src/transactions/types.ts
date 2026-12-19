export type TransactionItem = {
  id: number
  transactionId: string
  itemName: string
  quantity: number | null
  unitPrice: number | null
  totalPrice: number
  category: string | null
  ocrConfidence: number | null
}

export type Transaction = {
  id: string
  date: string
  merchant: string
  amount: number
  direction: 'EXPENSE' | 'INCOME'
  category: string | null
  paymentMode: string | null
  note: string | null
  tax: number | null
  source: string
  predictedCategory?: string | null
  items?: TransactionItem[]
}
