import type { SheetMeta, SheetMode } from '../lib/types'

const MODES: { value: SheetMode; label: string; hint: string }[] = [
  { value: 'auto', label: '自动识别', hint: '优先布局视口，其次图框；都没有则按整图显示（不再自动按空白拆分）' },
  { value: 'frame', label: '图框识别', hint: '按矩形图框拆分（模型空间里横排多张图）' },
  { value: 'layout', label: '按布局拆分', hint: '每个图纸空间布局 / 视口作为一张图' },
  { value: 'cluster', label: '空白间隔分区', hint: '按图元投影的空白带切开多张图' },
  { value: 'layer', label: '按图层分组', hint: '每个图层一张图，适合坐标重叠的叠图' },
  { value: 'none', label: '不拆分', hint: '整张图纸显示' },
]

interface Props {
  sheets: SheetMeta[]
  activeSheet: string | null
  requestedMode: SheetMode
  effectiveMode: string
  notice: string
  loading: boolean
  unitName: string
  totalEntities: number
  onSelect: (id: string | null) => void
  onMode: (mode: SheetMode) => void
}

function fmt(n: number): string {
  return n >= 10000 ? `${(n / 10000).toFixed(1)}万` : n.toLocaleString()
}

export default function SheetPanel({
  sheets,
  activeSheet,
  requestedMode,
  effectiveMode,
  notice,
  loading,
  unitName,
  totalEntities,
  onSelect,
  onMode,
}: Props) {
  const hint = MODES.find((m) => m.value === requestedMode)?.hint ?? ''
  const multi = sheets.length > 1

  return (
    <section className="panel sheet-panel">
      <h3 className="panel-title">
        图纸
        <span className="sheet-count" title="识别到的图纸数量">
          {loading ? '…' : sheets.length}
        </span>
      </h3>

      <label className="field sheet-mode-field">
        <span>拆分方式</span>
        <select
          className="sheet-select"
          value={requestedMode}
          onChange={(e) => onMode(e.target.value as SheetMode)}
          disabled={loading}
        >
          {MODES.map((m) => (
            <option key={m.value} value={m.value}>
              {m.label}
            </option>
          ))}
        </select>
      </label>
      <p className="hint sheet-hint" title={hint}>
        {hint}
      </p>
      {notice && <p className="sheet-notice">{notice}</p>}
      {requestedMode === 'auto' && effectiveMode && effectiveMode !== 'auto' && (
        <p className="hint">实际采用：{MODES.find((m) => m.value === effectiveMode)?.label ?? effectiveMode}</p>
      )}

      <div className="sheet-list">
        <button
          type="button"
          className={`sheet-item ${activeSheet === null ? 'active' : ''}`}
          onClick={() => onSelect(null)}
        >
          <span className="sheet-index">全</span>
          <span className="sheet-info">
            <span className="sheet-name">全部图纸</span>
            <span className="sheet-sub">{fmt(totalEntities)} 图元 · 完整视图</span>
          </span>
        </button>

        {sheets.map((s, i) => {
          const box = s.bbox
          const size = box
            ? `${Math.round(box[2] - box[0]).toLocaleString()} × ${Math.round(box[3] - box[1]).toLocaleString()} ${unitName}`
            : '—'
          return (
            <button
              key={s.id}
              type="button"
              className={`sheet-item ${activeSheet === s.id ? 'active' : ''}`}
              onClick={() => onSelect(s.id)}
              title={`${s.name}\n${s.entityCount.toLocaleString()} 图元 · ${size} · 来源：${s.label}`}
            >
              <span className="sheet-index">{String(i + 1).padStart(2, '0')}</span>
              <span className="sheet-info">
                <span className="sheet-name">{s.name}</span>
                <span className="sheet-sub">
                  {fmt(s.entityCount)} 图元 · {size}
                </span>
              </span>
              <span className="sheet-source" title={`识别依据：${s.label}`}>
                {s.label}
              </span>
            </button>
          )
        })}
      </div>

      {!multi && !loading && (
        <p className="hint">
          当前只识别到 1 张图纸。若 DXF 里确实有多张图，可换用「图框识别」「空白间隔分区」或「按图层分组」再试。
        </p>
      )}
    </section>
  )
}
