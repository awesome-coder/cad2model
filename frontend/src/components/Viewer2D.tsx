import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import type { CadEntity, Region } from '../lib/types'

interface View {
  cx: number
  cy: number
  scale: number
}

interface SheetFrame {
  bbox: number[] | null
  label: string
}

/** 画布内的一次拖拽：平移视图或拉框选区 */
type Interaction =
  | { mode: 'pan'; px: number; py: number; cx: number; cy: number }
  | { mode: 'select'; startX: number; startY: number; startPxX: number; startPxY: number }

function regionOfCorners(x1: number, y1: number, x2: number, y2: number): Region {
  return [Math.min(x1, x2), Math.min(y1, y2), Math.max(x1, x2), Math.max(y1, y2)]
}

interface Props {
  entities: CadEntity[]
  hiddenLayers: Set<string>
  bbox: number[] | null
  /** 初始适应窗口用的范围；缺省时用当前可见图元的包围盒 */
  fitBBox?: number[] | null
  resetKey: string
  /** 总览模式下叠加显示每张拆分图纸的边界与编号 */
  sheetFrames?: SheetFrame[]
  /** 已选中的三维范围（图纸单位）；null 表示整图 */
  region: Region | null
  /** 是否处于框选模式：此时拖拽是拉框而不是平移 */
  selecting: boolean
  /** 图纸单位 -> mm，用于显示选区尺寸 */
  unitToMm: number
  onRegionChange: (region: Region | null) => void
  onSelectingChange: (selecting: boolean) => void
  onCursor?: (p: { x: number; y: number } | null) => void
}

const BG = '#0b1016'
const MIN_SCALE = 1e-6
const MAX_SCALE = 1e6

function entityBBox(list: CadEntity[]): number[] | null {
  let minX = Infinity
  let minY = Infinity
  let maxX = -Infinity
  let maxY = -Infinity
  for (const e of list) {
    for (const p of e.points) {
      if (p[0] < minX) minX = p[0]
      if (p[1] < minY) minY = p[1]
      if (p[0] > maxX) maxX = p[0]
      if (p[1] > maxY) maxY = p[1]
    }
    if (e.radius && e.points.length) {
      const c = e.points[0]
      minX = Math.min(minX, c[0] - e.radius)
      minY = Math.min(minY, c[1] - e.radius)
      maxX = Math.max(maxX, c[0] + e.radius)
      maxY = Math.max(maxY, c[1] + e.radius)
    }
  }
  return minX > maxX ? null : [minX, minY, maxX, maxY]
}

/** 世界坐标包围盒与当前视口是否相交（大图纸时避免把视口外的图元塞进同一个 Path）。 */
function inView(e: CadEntity, minX: number, maxX: number, minY: number, maxY: number): boolean {
  if (e.points.length === 0) return false
  if (e.radius != null && e.points.length === 1) {
    const c = e.points[0]
    const r = e.radius
    return c[0] + r >= minX && c[0] - r <= maxX && c[1] + r >= minY && c[1] - r <= maxY
  }
  let a = Infinity
  let b = Infinity
  let c = -Infinity
  let d = -Infinity
  for (const p of e.points) {
    if (p[0] < a) a = p[0]
    if (p[0] > c) c = p[0]
    if (p[1] < b) b = p[1]
    if (p[1] > d) d = p[1]
  }
  return c >= minX && a <= maxX && d >= minY && b <= maxY
}

function niceStep(worldPerPixel: number): number {
  const raw = worldPerPixel * 64
  const mag = Math.pow(10, Math.floor(Math.log10(raw)))
  const norm = raw / mag
  const mult = norm < 1.5 ? 1 : norm < 3.5 ? 2 : norm < 7.5 ? 5 : 10
  return mult * mag
}

/** 把图元追加到当前 path（世界坐标）。 */
function addPath(ctx: CanvasRenderingContext2D, e: CadEntity) {
  switch (e.type) {
    case 'LINE':
    case 'POLYLINE':
    case 'FACE3D': {
      const pts = e.points
      if (pts.length < 2) return
      ctx.moveTo(pts[0][0], pts[0][1])
      for (let i = 1; i < pts.length; i++) ctx.lineTo(pts[i][0], pts[i][1])
      if (e.closed) ctx.closePath()
      return
    }
    case 'CIRCLE': {
      const c = e.points[0]
      if (!c || !e.radius) return
      ctx.moveTo(c[0] + e.radius, c[1])
      ctx.arc(c[0], c[1], e.radius, 0, Math.PI * 2)
      return
    }
    case 'ARC': {
      const c = e.points[0]
      if (!c || !e.radius) return
      const a0 = ((e.startAngle ?? 0) * Math.PI) / 180
      const a1 = ((e.endAngle ?? 0) * Math.PI) / 180
      ctx.moveTo(c[0] + e.radius * Math.cos(a0), c[1] + e.radius * Math.sin(a0))
      ctx.arc(c[0], c[1], e.radius, a0, a1 < a0 ? a1 + Math.PI * 2 : a1)
      return
    }
    default:
      return
  }
}

function draw(
  ctx: CanvasRenderingContext2D,
  args: {
    w: number
    h: number
    dpr: number
    view: View
    entities: CadEntity[]
    sheetFrames?: SheetFrame[]
    region: Region | null
    draft: Region | null
    unitToMm: number
  },
) {
  const { w, h, dpr, view, entities, sheetFrames, region, draft, unitToMm } = args
  ctx.setTransform(1, 0, 0, 1, 0, 0)
  ctx.fillStyle = BG
  ctx.fillRect(0, 0, w * dpr, h * dpr)

  // ---- 栅格（屏幕空间）
  const step = niceStep(1 / view.scale)
  const minX = view.cx - w / 2 / view.scale
  const maxX = view.cx + w / 2 / view.scale
  const minY = view.cy - h / 2 / view.scale
  const maxY = view.cy + h / 2 / view.scale
  const sx = (x: number) => (x - view.cx) * view.scale + w / 2
  const sy = (y: number) => h / 2 - (y - view.cy) * view.scale

  ctx.setTransform(dpr, 0, 0, dpr, 0, 0)
  ctx.lineWidth = 1
  ctx.strokeStyle = 'rgba(120, 155, 180, 0.07)'
  ctx.beginPath()
  for (let x = Math.ceil(minX / step) * step; x <= maxX; x += step) {
    const px = Math.round(sx(x)) + 0.5
    ctx.moveTo(px, 0)
    ctx.lineTo(px, h)
  }
  for (let y = Math.ceil(minY / step) * step; y <= maxY; y += step) {
    const py = Math.round(sy(y)) + 0.5
    ctx.moveTo(0, py)
    ctx.lineTo(w, py)
  }
  ctx.stroke()

  // ---- 原点坐标轴
  ctx.strokeStyle = 'rgba(77, 208, 225, 0.28)'
  ctx.beginPath()
  if (minX < 0 && maxX > 0) {
    const px = Math.round(sx(0)) + 0.5
    ctx.moveTo(px, 0)
    ctx.lineTo(px, h)
  }
  if (minY < 0 && maxY > 0) {
    const py = Math.round(sy(0)) + 0.5
    ctx.moveTo(0, py)
    ctx.lineTo(w, py)
  }
  ctx.stroke()

  // ---- 图元（世界空间，Y 轴翻转由矩阵完成）
  ctx.setTransform(
    view.scale * dpr,
    0,
    0,
    -view.scale * dpr,
    (w / 2 - view.cx * view.scale) * dpr,
    (h / 2 + view.cy * view.scale) * dpr,
  )
  ctx.lineCap = 'round'
  ctx.lineJoin = 'round'
  ctx.lineWidth = 1.15 / (view.scale * dpr)

  const groups = new Map<string, CadEntity[]>()
  const points: CadEntity[] = []
  const texts: CadEntity[] = []
  for (const e of entities) {
    if (!inView(e, minX, maxX, minY, maxY)) continue
    if (e.type === 'POINT') {
      points.push(e)
      continue
    }
    if (e.type === 'TEXT') {
      texts.push(e)
      continue
    }
    const list = groups.get(e.color)
    if (list) list.push(e)
    else groups.set(e.color, [e])
  }
  for (const [color, list] of groups) {
    ctx.strokeStyle = color
    // 单个 Path 塞几十万条线会让 Chrome 卡死，按批 flush
    ctx.beginPath()
    let count = 0
    for (const e of list) {
      addPath(ctx, e)
      if (++count % 2000 === 0) {
        ctx.stroke()
        ctx.beginPath()
      }
    }
    ctx.stroke()
  }

  // ---- 点与文字（屏幕空间，避免字形翻转）
  ctx.setTransform(dpr, 0, 0, dpr, 0, 0)
  ctx.fillStyle = '#ffd93d'
  for (const e of points) {
    const p = e.points[0]
    if (!p) continue
    ctx.fillRect(sx(p[0]) - 1.5, sy(p[1]) - 1.5, 3, 3)
  }
  for (const e of texts) {
    if (!e.text) continue
    const p = e.points[0]
    if (!p) continue
    const fontSize = (e.textHeight ?? 2.5) * view.scale
    if (fontSize < 5 || fontSize > 600) continue
    ctx.save()
    ctx.translate(sx(p[0]), sy(p[1]))
    ctx.rotate(-((e.rotation ?? 0) * Math.PI) / 180)
    ctx.fillStyle = e.color
    ctx.font = `${fontSize}px ui-sans-serif, system-ui, "PingFang SC", sans-serif`
    ctx.textBaseline = 'bottom'
    ctx.fillText(e.text, 0, 0)
    ctx.restore()
  }

  // ---- 总览：把每张拆分图纸的边界与编号叠加到画面上
  if (sheetFrames && sheetFrames.length > 1) {
    ctx.save()
    ctx.font = '11px ui-monospace, SFMono-Regular, Menlo, monospace'
    ctx.textBaseline = 'middle'
    sheetFrames.forEach((frame, i) => {
      const b = frame.bbox
      if (!b) return
      const x0 = sx(b[0])
      const x1 = sx(b[2])
      const y0 = sy(b[3])
      const y1 = sy(b[1])
      if (x1 < -20 || x0 > w + 20 || y1 < -20 || y0 > h + 20) return
      ctx.setLineDash([6, 4])
      ctx.lineWidth = 1.2
      ctx.strokeStyle = 'rgba(77, 208, 225, 0.5)'
      ctx.strokeRect(x0, y0, x1 - x0, y1 - y0)
      ctx.setLineDash([])

      const full = `${String(i + 1).padStart(2, '0')} ${frame.label}`
      const label = full.length > 26 ? `${full.slice(0, 25)}…` : full
      const labelW = Math.min(ctx.measureText(label).width + 12, 240)
      const bx = Math.max(4, Math.min(w - labelW - 4, x0 + 6))
      const by = Math.max(4, Math.min(h - 22, y0 + 6))
      ctx.fillStyle = 'rgba(8, 15, 21, 0.88)'
      ctx.fillRect(bx, by, labelW, 18)
      ctx.strokeStyle = 'rgba(77, 208, 225, 0.75)'
      ctx.lineWidth = 1
      ctx.strokeRect(bx, by, labelW, 18)
      ctx.fillStyle = '#8be9f2'
      ctx.fillText(label, bx + 6, by + 9)
    })
    ctx.restore()
  }

  // ---- 框选区域：压暗选区外 + 虚线边框 + 尺寸（屏幕空间）
  const scope = draft ?? region
  if (scope) {
    const x0 = sx(scope[0])
    const x1 = sx(scope[2])
    const y0 = sy(scope[3])
    const y1 = sy(scope[1])
    const left = Math.max(0, Math.min(w, x0))
    const right = Math.max(0, Math.min(w, x1))
    const top = Math.max(0, Math.min(h, y0))
    const bottom = Math.max(0, Math.min(h, y1))

    ctx.save()
    ctx.fillStyle = 'rgba(4, 8, 12, 0.52)'
    if (top > 0) ctx.fillRect(0, 0, w, top)
    if (bottom < h) ctx.fillRect(0, bottom, w, h - bottom)
    if (bottom > top) {
      if (left > 0) ctx.fillRect(0, top, left, bottom - top)
      if (right < w) ctx.fillRect(right, top, w - right, bottom - top)
    }

    if (right > left && bottom > top) {
      ctx.setLineDash([6, 4])
      ctx.lineWidth = 1.5
      ctx.strokeStyle = 'rgba(77, 208, 225, 0.95)'
      ctx.strokeRect(left + 0.5, top + 0.5, Math.max(0, right - left - 1), Math.max(0, bottom - top - 1))
      ctx.setLineDash([])

      const wmm = (scope[2] - scope[0]) * unitToMm
      const hmm = (scope[3] - scope[1]) * unitToMm
      const label = `选区 ${Math.round(wmm).toLocaleString()} × ${Math.round(hmm).toLocaleString()} mm`
      ctx.font = '11px ui-monospace, SFMono-Regular, Menlo, monospace'
      const tw = ctx.measureText(label).width + 12
      const bx = Math.max(4, Math.min(w - tw - 4, left + 6))
      const by = top > 24 ? top - 22 : top + 6
      ctx.fillStyle = 'rgba(8, 15, 21, 0.9)'
      ctx.fillRect(bx, by, tw, 18)
      ctx.strokeStyle = 'rgba(77, 208, 225, 0.8)'
      ctx.lineWidth = 1
      ctx.strokeRect(bx, by, tw, 18)
      ctx.fillStyle = '#8be9f2'
      ctx.fillText(label, bx + 6, by + 9)
    }
    ctx.restore()
  }
}

export default function Viewer2D({
  entities,
  hiddenLayers,
  bbox,
  fitBBox,
  resetKey,
  sheetFrames,
  region,
  selecting,
  unitToMm,
  onRegionChange,
  onSelectingChange,
  onCursor,
}: Props) {
  const wrapRef = useRef<HTMLDivElement>(null)
  const canvasRef = useRef<HTMLCanvasElement>(null)
  const [size, setSize] = useState({ w: 0, h: 0 })
  const [view, setView] = useState<View>({ cx: 0, cy: 0, scale: 1 })
  const [draft, setDraft] = useState<Region | null>(null)
  const viewRef = useRef(view)
  const interactionRef = useRef<Interaction | null>(null)
  const fittedRef = useRef('')

  useEffect(() => {
    viewRef.current = view
  }, [view])

  // 退出框选模式时清掉未完成的草稿
  useEffect(() => {
    if (!selecting) {
      if (interactionRef.current?.mode === 'select') interactionRef.current = null
      setDraft(null)
    }
  }, [selecting])

  // Esc 取消框选
  useEffect(() => {
    if (!selecting) return
    const onKey = (ev: KeyboardEvent) => {
      if (ev.key === 'Escape') {
        interactionRef.current = null
        setDraft(null)
        onSelectingChange(false)
      }
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [selecting, onSelectingChange])

  const visible = useMemo(
    () => entities.filter((e) => !hiddenLayers.has(e.layer)),
    [entities, hiddenLayers],
  )
  const box = useMemo(
    () => fitBBox ?? (visible.length ? entityBBox(visible) : bbox),
    [fitBBox, visible, bbox],
  )

  useEffect(() => {
    const el = wrapRef.current
    if (!el) return
    const apply = () => setSize({ w: el.clientWidth, h: el.clientHeight })
    apply()
    const ro = new ResizeObserver(apply)
    ro.observe(el)
    return () => ro.disconnect()
  }, [])

  const fit = useCallback(() => {
    const el = wrapRef.current
    if (!el || !box) return
    const w = el.clientWidth || 1
    const h = el.clientHeight || 1
    const bw = Math.max(box[2] - box[0], 1e-6)
    const bh = Math.max(box[3] - box[1], 1e-6)
    setView({
      cx: (box[0] + box[2]) / 2,
      cy: (box[1] + box[3]) / 2,
      scale: Math.min(w / bw, h / bh) * 0.86,
    })
  }, [box])

  // 初始 fit 可能发生在图元/墙体范围就绪之前，范围变化后重新适应一次
  useEffect(() => {
    fittedRef.current = ''
  }, [fitBBox])

  // 仅在「换图纸」时自动适应窗口，切换图层不打断当前视角
  useEffect(() => {
    if (!box) return
    if (fittedRef.current === resetKey) return
    fittedRef.current = resetKey
    fit()
  }, [box, resetKey, fit])


  useEffect(() => {
    const canvas = canvasRef.current
    if (!canvas || size.w === 0 || size.h === 0) return
    const dpr = Math.min(window.devicePixelRatio || 1, 2)
    canvas.width = Math.round(size.w * dpr)
    canvas.height = Math.round(size.h * dpr)
    const ctx = canvas.getContext('2d')
    if (!ctx) return
    draw(ctx, { w: size.w, h: size.h, dpr, view, entities: visible, sheetFrames, region, draft, unitToMm })
  }, [size, view, visible, sheetFrames, region, draft, unitToMm])

  useEffect(() => {
    const el = canvasRef.current
    if (!el) return
    const onWheel = (ev: WheelEvent) => {
      ev.preventDefault()
      const rect = el.getBoundingClientRect()
      const mx = ev.clientX - rect.left
      const my = ev.clientY - rect.top
      const factor = Math.exp(-ev.deltaY * 0.0015)
      setView((v) => {
        const worldX = v.cx + (mx - size.w / 2) / v.scale
        const worldY = v.cy - (my - size.h / 2) / v.scale
        const scale = Math.min(MAX_SCALE, Math.max(MIN_SCALE, v.scale * factor))
        return {
          scale,
          cx: worldX - (mx - size.w / 2) / scale,
          cy: worldY + (my - size.h / 2) / scale,
        }
      })
    }
    el.addEventListener('wheel', onWheel, { passive: false })
    return () => el.removeEventListener('wheel', onWheel)
  }, [size])

  const toWorld = (clientX: number, clientY: number) => {
    const el = canvasRef.current
    if (!el) return null
    const rect = el.getBoundingClientRect()
    const v = viewRef.current
    return {
      x: v.cx + (clientX - rect.left - size.w / 2) / v.scale,
      y: v.cy - (clientY - rect.top - size.h / 2) / v.scale,
    }
  }

  return (
    <div className="viewer" ref={wrapRef}>
      <canvas
        ref={canvasRef}
        className={`viewer-canvas ${selecting ? 'selecting' : ''}`}
        style={{ width: size.w || '100%', height: size.h || '100%' }}
        onPointerDown={(e) => {
          e.currentTarget.setPointerCapture(e.pointerId)
          const world = toWorld(e.clientX, e.clientY)
          if (selecting && world) {
            interactionRef.current = {
              mode: 'select',
              startX: world.x,
              startY: world.y,
              startPxX: e.clientX,
              startPxY: e.clientY,
            }
            setDraft([world.x, world.y, world.x, world.y])
          } else {
            interactionRef.current = { mode: 'pan', px: e.clientX, py: e.clientY, cx: view.cx, cy: view.cy }
          }
        }}
        onPointerMove={(e) => {
          const it = interactionRef.current
          if (it?.mode === 'pan') {
            setView({
              cx: it.cx - (e.clientX - it.px) / view.scale,
              cy: it.cy + (e.clientY - it.py) / view.scale,
              scale: view.scale,
            })
          } else if (it?.mode === 'select') {
            const world = toWorld(e.clientX, e.clientY)
            if (world) setDraft(regionOfCorners(it.startX, it.startY, world.x, world.y))
          }
          const world = toWorld(e.clientX, e.clientY)
          onCursor?.(world)
        }}
        onPointerUp={(e) => {
          const it = interactionRef.current
          interactionRef.current = null
          if (e.currentTarget.hasPointerCapture(e.pointerId)) {
            e.currentTarget.releasePointerCapture(e.pointerId)
          }
          if (it?.mode !== 'select') return
          setDraft(null)
          const world = toWorld(e.clientX, e.clientY)
          if (!world) return
          const movedPx = Math.max(Math.abs(e.clientX - it.startPxX), Math.abs(e.clientY - it.startPxY))
          const next = regionOfCorners(it.startX, it.startY, world.x, world.y)
          if (movedPx >= 4 && next[2] - next[0] > 0 && next[3] - next[1] > 0) {
            onRegionChange(next)
            onSelectingChange(false)
          }
        }}
        onPointerCancel={() => {
          interactionRef.current = null
          setDraft(null)
        }}
        onPointerLeave={() => {
          if (interactionRef.current?.mode === 'pan') interactionRef.current = null
          onCursor?.(null)
        }}
        onDoubleClick={() => {
          if (!selecting) fit()
        }}
      />
      <div className="viewer-toolbar">
        <button type="button" onClick={() => setView((v) => ({ ...v, scale: v.scale * 1.3 }))} title="放大">
          +
        </button>
        <button type="button" onClick={() => setView((v) => ({ ...v, scale: v.scale / 1.3 }))} title="缩小">
          −
        </button>
        <button type="button" onClick={fit} title="适应窗口">
          ⤢
        </button>
        <span className="toolbar-sep" />
        <button
          type="button"
          className={selecting ? 'active' : ''}
          title={selecting ? '拖拽框选三维范围，Esc 取消' : '框选三维范围：只拉伸选区内的图元'}
          aria-pressed={selecting}
          onClick={() => {
            setDraft(null)
            onSelectingChange(!selecting)
          }}
        >
          ▭
        </button>
        {region && (
          <button type="button" title="清除选区，恢复整图建模" onClick={() => onRegionChange(null)}>
            ✕
          </button>
        )}
      </div>
      <div className="viewer-hint">
        {selecting
          ? '在图上拖拽框选三维区域 · Esc 取消'
          : region
            ? '已框选三维范围 · 拖拽平移 · 滚轮缩放'
            : '拖拽平移 · 滚轮缩放 · 双击适应窗口'}
      </div>
    </div>
  )
}
