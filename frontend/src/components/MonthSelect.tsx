type Props = {
  value: string
  maxMonth: string
  onChange: (month: string) => void
  label?: string
}

const MONTHS = [
  'January', 'February', 'March', 'April', 'May', 'June',
  'July', 'August', 'September', 'October', 'November', 'December',
]

export function MonthSelect({ value, maxMonth, onChange }: Props) {
  const [yearText, monthText] = value.split('-')
  const [maxYearText, maxMonthText] = maxMonth.split('-')
  const year = Number(yearText)
  const month = Number(monthText)
  const maxYear = Number(maxYearText)
  const maxMonthNumber = Number(maxMonthText)
  const years = Array.from({ length: 10 }, (_, index) => maxYear - index)

  function emit(nextMonth: number, nextYear: number) {
    const candidate = `${nextYear}-${String(nextMonth).padStart(2, '0')}`
    if (candidate <= maxMonth) onChange(candidate)
  }

  return (
    <span className="month-split">
      <select className="control month-select month-select-month" aria-label="Month" value={monthText}
        onChange={(event) => emit(Number(event.target.value), year)}>
        {MONTHS.map((name, index) => {
          const monthNumber = index + 1
          const disabled = year === maxYear && monthNumber > maxMonthNumber
          return (
            <option key={name} value={String(monthNumber).padStart(2, '0')} disabled={disabled}>{name}</option>
          )
        })}
      </select>
      <select className="control month-select month-select-year" aria-label="Year" value={yearText}
        onChange={(event) => emit(month, Number(event.target.value))}>
        {years.map((optionYear) => (
          <option key={optionYear} value={optionYear}>{optionYear}</option>
        ))}
      </select>
    </span>
  )
}
