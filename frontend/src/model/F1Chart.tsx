import { CartesianGrid, Legend, Line, LineChart, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts'

type Props = { versions: { version: number; macroF1: number; promoted: boolean }[] }

export function F1Chart({ versions }: Props) {
  const data = versions.map((version) => ({ version: `v${version.version}`, macroF1: version.macroF1 * 100 }))
  return (
    <div className="chart-frame">
      <ResponsiveContainer width="100%" height="100%">
        <LineChart data={data} margin={{ right: 14, top: 12 }}>
          <CartesianGrid stroke="var(--border)" vertical={false} />
          <XAxis dataKey="version" tick={{ fill: 'var(--muted)', fontSize: 11 }} />
          <YAxis domain={[0, 100]} width={42} tick={{ fill: 'var(--muted)', fontSize: 11 }} tickFormatter={(value: number) => `${value}%`} />
          <Tooltip contentStyle={{ background: 'var(--surface)', borderColor: 'var(--border)', borderRadius: 8 }}
            itemStyle={{ color: 'var(--ink)' }} formatter={(value) => `${Number(value).toFixed(2)}%`} />
          <Legend />
          <Line dataKey="macroF1" name="Macro-F1" dot strokeWidth={2.5} stroke="var(--accent)" />
        </LineChart>
      </ResponsiveContainer>
    </div>
  )
}
