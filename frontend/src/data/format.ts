const currency = new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR' })
const chartCurrency = new Intl.NumberFormat('en-IN', {
  style: 'currency', currency: 'INR', maximumFractionDigits: 1, notation: 'compact',
})
const indiaDay = new Intl.DateTimeFormat('en-CA', {
  timeZone: 'Asia/Kolkata', year: 'numeric', month: '2-digit', day: '2-digit',
})
const localDate = new Intl.DateTimeFormat('en-IN', {
  day: 'numeric', month: 'short', year: 'numeric', timeZone: 'UTC',
})

export const rupees = (value: number) => currency.format(value)
export const compactRupees = (value: number) => chartCurrency.format(value)
export const displayDate = (value: string) => localDate.format(new Date(`${value}T00:00:00Z`))

export function todayInIndia() {
  const parts = Object.fromEntries(indiaDay.formatToParts(new Date()).map(({ type, value }) => [type, value]))
  return `${parts.year}-${parts.month}-${parts.day}`
}
