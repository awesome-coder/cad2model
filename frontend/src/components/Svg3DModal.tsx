import { useCallback, useEffect, useRef, useState } from 'react'
import Viewer3D from './Viewer3D'
import { buildSvg3D, type Svg3DResult } from '../lib/svg3d'
import type { MeshPayload } from '../lib/types'

interface Props {
  open: boolean
  onClose: () => void
}

const MAX_BYTES = 16 * 1024 * 1024

export default function Svg3DModal({ open, onClose }: Props) {
  const inputRef = useRef<HTMLInputElement>(null)
  const [text, setText] = useState('')
  const [fileName, setFileName] = useState('')
  const [mesh, setMesh] = useState<MeshPayload | null>(null)
  const [stats, setStats] = useState<Svg3DResult['stats'] | null>(null)
  const [labels, setLabels] = useState<string[]>([])
  const [floors, setFloors] = useState(3)
  const [floorHeight, setFloorHeight] = useState(3500)
  const [equipmentHeight, setEquipmentHeight] = useState(1200)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [over, setOver] = useState(false)

  useEffect(() => {
    if (!open) return
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') onClose()
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [open, onClose])

  useEffect(() => {
    if (!open || !text) return
    let cancelled = false
    setBusy(true)
    const timer = window.setTimeout(() => {
      try {
        const result = buildSvg3D(text, { floors, floorHeight, equipmentHeight })
        if (cancelled) return
        setMesh(result.mesh)
        setStats(result.stats)
        setLabels(result.labels)
        setError(null)
      } catch (e) {
        if (cancelled) return
        setMesh(null)
        setStats(null)
        setLabels([])
        setError((e as Error).message)
      } finally {
        if (!cancelled) setBusy(false)
      }
    }, 80)
    return () => {
      cancelled = true
      window.clearTimeout(timer)
    }
  }, [open, text, floors, floorHeight, equipmentHeight])

  const readFile = useCallback(async (file: File) => {
    setError(null)
    if (!/\.svg$/i.test(file.name)) {
      setError('请选择 .svg 文件（矢量 SVG）')
      return
    }
    if (file.size > MAX_BYTES) {
      setError('SVG 不得超过 16MB')
      return
    }
    try {
      const content = await file.text()
      setFileName(file.name)
      setText(content)
    } catch (e) {
      setError(`读取文件失败：${(e as Error).message}`)
    }
  }, [])

  const loadDemo = useCallback(async () => {
    setError(null)
    try {
      const res = await fetch('/industrial-demo.svg')
      if (!res.ok) throw new Error(`HTTP ${res.status}`)
      setText(await res.text())
      setFileName('industrial-demo.svg')
    } catch (e) {
      setError(`加载示例失败：${(e as Error).message}`)
    }
  }, [])

  if (!open) return null

  return (
    <div className="svg3d-overlay" onMouseDown={onClose}>
      <section className="svg3d-modal" onMouseDown={(e) => e.stopPropagation()}>
        <header className="svg3d-head">
          <div>
            <h2>SVG 自动生成 3D · 工控场景</h2>
            <p>从矢量总平面识别建筑 / 楼层 / 设备 / 管线，生成工业控制风格三维场景</p>
          </div>
          <button type="button" className="svg3d-close" onClick={onClose} aria-label="关闭">
            ×
          </button>
        </header>

        <div className="svg3d-body">
          <aside className="svg3d-side">
            <div
              className={`svg3d-drop ${over ? 'over' : ''}`}
              onClick={() => inputRef.current?.click()}
              onDragOver={(e) => { e.preventDefault(); setOver(true) }}
              onDragLeave={() => setOver(false)}
              onDrop={(e) => {
                e.preventDefault()
                setOver(false)
                const file = e.dataTransfer.files?.[0]
                if (file) void readFile(file)
              }}
            >
              <strong>{busy ? '正在生成三维场景…' : '拖入 SVG 或点击选择'}</strong>
              <span>{fileName || '支持 rect / polygon / path / circle / text'}</span>
            </div>
            <input
              ref={inputRef}
              type="file"
              accept=".svg,image/svg+xml"
              hidden
              onChange={(e) => {
                const file = e.target.files?.[0]
                if (file) void readFile(file)
                e.target.value = ''
              }}
            />
            <div className="row-actions">
              <button type="button" className="btn" onClick={() => void loadDemo()} disabled={busy}>
                示例 SVG
              </button>
              <button type="button" className="btn" onClick={() => inputRef.current?.click()} disabled={busy}>
                选择文件
              </button>
            </div>

            <label className="field">
              <span>默认楼层 <b>{floors} 层</b></span>
              <input type="range" min={1} max={10} step={1} value={floors} onChange={(e) => setFloors(Number(e.target.value))} />
            </label>
            <label className="field">
              <span>层高 <b>{floorHeight} mm</b></span>
              <input type="range" min={2200} max={6000} step={100} value={floorHeight} onChange={(e) => setFloorHeight(Number(e.target.value))} />
            </label>
            <label className="field">
              <span>设备高度 <b>{equipmentHeight} mm</b></span>
              <input type="range" min={400} max={4000} step={100} value={equipmentHeight} onChange={(e) => setEquipmentHeight(Number(e.target.value))} />
            </label>

            {error && <div className="svg3d-error">{error}</div>}
            {stats && (
              <div className="svg3d-stats">
                <span>建筑 <b>{stats.buildings}</b></span>
                <span>设备 <b>{stats.equipment}</b></span>
                <span>管线 <b>{stats.pipes}</b></span>
                <span>三角面 <b>{stats.triangles.toLocaleString()}</b></span>
              </div>
            )}
            {labels.length > 0 && (
              <div className="svg3d-labels">
                <h4>识别到的对象</h4>
                <div>{labels.map((l) => <span key={l}>{l}</span>)}</div>
              </div>
            )}
          </aside>

          <div className="svg3d-viewer">
            <Viewer3D
              mesh={mesh}
              loading={busy}
              wireframe={false}
              showLegend={false}
              emptyText="上传 SVG 总平面，或点「示例 SVG」查看工控厂区 3D"
            />
          </div>
        </div>
      </section>
    </div>
  )
}
