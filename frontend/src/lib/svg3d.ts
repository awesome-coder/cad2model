import * as THREE from 'three'
import type { MeshPayload } from './types'

export interface Svg3DOptions {
  floors: number
  floorHeight: number
  equipmentHeight: number
}

export interface Svg3DStats {
  buildings: number
  equipment: number
  pipes: number
  triangles: number
}

export interface Svg3DResult {
  mesh: MeshPayload
  stats: Svg3DStats
  labels: string[]
}

type Pt = [number, number]
type Mat = [number, number, number, number, number, number]

interface SvgShape {
  points: Pt[]
  closed: boolean
  role: string
  hint: string
}

interface SvgLabel {
  text: string
  x: number
  y: number
}

const ID: Mat = [1, 0, 0, 1, 0, 0]

function mul(m: Mat, n: Mat): Mat {
  return [
    m[0] * n[0] + m[2] * n[1],
    m[1] * n[0] + m[3] * n[1],
    m[0] * n[2] + m[2] * n[3],
    m[1] * n[2] + m[3] * n[3],
    m[0] * n[4] + m[2] * n[5] + m[4],
    m[1] * n[4] + m[3] * n[5] + m[5],
  ]
}

function apply(m: Mat, x: number, y: number): Pt {
  return [m[0] * x + m[2] * y + m[4], m[1] * x + m[3] * y + m[5]]
}

function parseTransform(value: string | null): Mat {
  if (!value) return ID
  let m: Mat = ID
  const re = /([a-zA-Z]+)\s*\(([^)]*)\)/g
  let match: RegExpExecArray | null
  while ((match = re.exec(value))) {
    const args = match[2].split(/[\s,]+/).filter(Boolean).map(Number)
    const name = match[1].toLowerCase()
    let next: Mat = ID
    if (name === 'translate') next = [1, 0, 0, 1, args[0] || 0, args[1] || 0]
    else if (name === 'scale') next = [args[0] ?? 1, 0, 0, args[1] ?? args[0] ?? 1, 0, 0]
    else if (name === 'matrix' && args.length >= 6) next = args.slice(0, 6) as Mat
    else if (name === 'rotate') {
      const a = (args[0] || 0) * Math.PI / 180
      const c = Math.cos(a)
      const s = Math.sin(a)
      const cx = args[1] || 0
      const cy = args[2] || 0
      next = mul(mul([1, 0, 0, 1, cx, cy], [c, s, -s, c, 0, 0]), [1, 0, 0, 1, -cx, -cy])
    }
    m = mul(m, next)
  }
  return m
}

function parsePoints(value: string | null, m: Mat): Pt[] {
  if (!value) return []
  const nums = value.trim().split(/[\s,]+/).map(Number).filter((n) => Number.isFinite(n))
  const out: Pt[] = []
  for (let i = 0; i + 1 < nums.length; i += 2) out.push(apply(m, nums[i], nums[i + 1]))
  return out
}

function polygonArea(points: Pt[]): number {
  let sum = 0
  for (let i = 0; i < points.length; i++) {
    const a = points[i]
    const b = points[(i + 1) % points.length]
    sum += a[0] * b[1] - b[0] * a[1]
  }
  return Math.abs(sum) / 2
}

function pointInPolygon(p: Pt, poly: Pt[]): boolean {
  let inside = false
  for (let i = 0, j = poly.length - 1; i < poly.length; j = i++) {
    const xi = poly[i][0]
    const yi = poly[i][1]
    const xj = poly[j][0]
    const yj = poly[j][1]
    if ((yi > p[1]) !== (yj > p[1])
      && p[0] < ((xj - xi) * (p[1] - yi)) / (yj - yi + 1e-12) + xi) {
      inside = !inside
    }
  }
  return inside
}

function pathShapes(d: string, m: Mat): SvgShape[] {
  const tokens = d.match(/[MmLlHhVvCcSsQqTtAaZz]|-?\d*\.?\d+(?:e[-+]?\d+)?/gi) || []
  const shapes: SvgShape[] = []
  let i = 0
  let cmd = ''
  let current: Pt = [0, 0]
  let start: Pt = [0, 0]
  let points: Pt[] = []
  let closed = false

  const push = () => {
    if (points.length >= 2) shapes.push({ points, closed, role: '', hint: '' })
    points = []
    closed = false
  }
  const num = () => Number(tokens[i++])
  const point = (relative: boolean, x: number, y: number): Pt => {
    const p: Pt = relative ? [current[0] + x, current[1] + y] : [x, y]
    return apply(m, p[0], p[1])
  }

  while (i < tokens.length) {
    const token = tokens[i]
    if (/^[a-z]$/i.test(token)) {
      cmd = token
      i++
      if (cmd === 'z' || cmd === 'Z') {
        closed = true
        push()
        current = start
        cmd = ''
        continue
      }
    } else if (!cmd) {
      i++
      continue
    }
    const rel = cmd === cmd.toLowerCase()
    const c = cmd.toUpperCase()
    if (c === 'M') {
      const x = num()
      const y = num()
      push()
      current = point(rel, x, y)
      start = current
      points = [current]
    } else if (c === 'L') {
      const x = num()
      const y = num()
      current = point(rel, x, y)
      points.push(current)
    } else if (c === 'H') {
      const x = num()
      current = apply(m, rel ? current[0] + x : x, current[1])
      points.push(current)
    } else if (c === 'V') {
      const y = num()
      current = apply(m, current[0], rel ? current[1] + y : y)
      points.push(current)
    } else if (c === 'C' || c === 'S' || c === 'Q' || c === 'T' || c === 'A') {
      // 对工业示意图里的曲线/圆弧，取终点做折线近似
      const take = c === 'C' ? 6 : c === 'S' || c === 'Q' ? 4 : c === 'T' ? 2 : 7
      let x = current[0]
      let y = current[1]
      for (let k = 0; k < take; k++) {
        const v = num()
        if (k === take - 2) x = v
        if (k === take - 1) y = v
      }
      current = point(rel, x, y)
      points.push(current)
    } else {
      i++
    }
  }
  push()
  return shapes
}

function roleHint(text: string): string {
  const s = text.toLowerCase()
  if (/building|建筑|厂房|车间|仓库|办公楼|控制楼|楼栋|主楼/.test(s)) return 'building'
  if (/equip|设备|pump|泵|tank|罐|柜|机|风机|机组|储罐/.test(s)) return 'equipment'
  if (/pipe|管线|管道|工艺|输送/.test(s)) return 'pipe'
  if (/site|用地|红线|边界/.test(s)) return 'site'
  return ''
}

function parseSvg(text: string): { shapes: SvgShape[]; labels: SvgLabel[]; hasImage: boolean } {
  const doc = new DOMParser().parseFromString(text, 'image/svg+xml')
  if (doc.querySelector('parsererror')) throw new Error('SVG 文件格式错误，无法解析')
  const root = doc.documentElement
  if (!root || root.tagName.toLowerCase() !== 'svg') throw new Error('不是有效的 SVG 文件')
  const shapes: SvgShape[] = []
  const labels: SvgLabel[] = []
  const hasImage = Boolean(root.querySelector('image'))

  const walk = (el: Element, parent: Mat, parentHint: string) => {
    const tag = el.tagName.toLowerCase()
    if (tag === 'defs' || tag === 'clippath' || tag === 'mask' || tag === 'symbol') return
    const hint = `${parentHint} ${el.getAttribute('data-role') || ''} ${el.id || ''} ${el.getAttribute('class') || ''}`.toLowerCase()
    const m = mul(parent, parseTransform(el.getAttribute('transform')))
    if (tag === 'g' || tag === 'svg') {
      for (const child of Array.from(el.children)) walk(child, m, hint)
      return
    }
    if (tag === 'text') {
      const t = (el.textContent || '').replace(/\s+/g, ' ').trim()
      if (t) {
        const p = apply(m, Number(el.getAttribute('x') || 0), Number(el.getAttribute('y') || 0))
        labels.push({ text: t, x: p[0], y: p[1] })
      }
      return
    }
    let pts: Pt[] = []
    let closed = false
    if (tag === 'rect') {
      const x = Number(el.getAttribute('x') || 0)
      const y = Number(el.getAttribute('y') || 0)
      const w = Number(el.getAttribute('width') || 0)
      const h = Number(el.getAttribute('height') || 0)
      if (w > 0 && h > 0) {
        pts = [
          apply(m, x, y), apply(m, x + w, y),
          apply(m, x + w, y + h), apply(m, x, y + h),
        ]
        closed = true
      }
    } else if (tag === 'polygon' || tag === 'polyline') {
      pts = parsePoints(el.getAttribute('points'), m)
      closed = tag === 'polygon'
    } else if (tag === 'line') {
      const x1 = Number(el.getAttribute('x1') || 0)
      const y1 = Number(el.getAttribute('y1') || 0)
      const x2 = Number(el.getAttribute('x2') || 0)
      const y2 = Number(el.getAttribute('y2') || 0)
      pts = [apply(m, x1, y1), apply(m, x2, y2)]
    } else if (tag === 'circle' || tag === 'ellipse') {
      const cx = Number(el.getAttribute('cx') || 0)
      const cy = Number(el.getAttribute('cy') || 0)
      const rx = tag === 'circle' ? Number(el.getAttribute('r') || 0) : Number(el.getAttribute('rx') || 0)
      const ry = tag === 'circle' ? rx : Number(el.getAttribute('ry') || 0)
      if (rx > 0 && ry > 0) {
        for (let k = 0; k < 28; k++) {
          const a = Math.PI * 2 * k / 28
          pts.push(apply(m, cx + Math.cos(a) * rx, cy + Math.sin(a) * ry))
        }
        closed = true
      }
    } else if (tag === 'path') {
      const subs = pathShapes(el.getAttribute('d') || '', m)
      for (const s of subs) {
        s.role = roleHint(hint)
        s.hint = hint
        if (s.points.length >= 2) shapes.push(s)
      }
      return
    }
    if (pts.length >= 2) {
      shapes.push({ points: pts, closed, role: roleHint(hint), hint })
    }
  }
  walk(root, ID, '')
  return { shapes, labels, hasImage }
}

function inferFloors(label: string): number | null {
  const m = label.match(/(\d+)\s*[Ff]|(\d+)\s*层|([一二三四五六七八九十]+)层/)
  if (!m) return null
  if (m[1]) return Math.min(30, Math.max(1, Number(m[1])))
  if (m[2]) return Math.min(30, Math.max(1, Number(m[2])))
  const map: Record<string, number> = { 一: 1, 二: 2, 三: 3, 四: 4, 五: 5, 六: 6, 七: 7, 八: 8, 九: 9, 十: 10 }
  return map[m[3]] ?? null
}

class MeshBuilder {
  positions: number[] = []
  normals: number[] = []
  colors: number[] = []
  indices: number[] = []

  triangle(a: Pt3, b: Pt3, c: Pt3, color: number[]) {
    const ab: Pt3 = [b[0] - a[0], b[1] - a[1], b[2] - a[2]]
    const ac: Pt3 = [c[0] - a[0], c[1] - a[1], c[2] - a[2]]
    const n = [
      ab[1] * ac[2] - ab[2] * ac[1],
      ab[2] * ac[0] - ab[0] * ac[2],
      ab[0] * ac[1] - ab[1] * ac[0],
    ]
    const len = Math.hypot(n[0], n[1], n[2]) || 1
    const base = this.positions.length / 3
    for (const p of [a, b, c]) {
      this.positions.push(p[0], p[1], p[2])
      this.normals.push(n[0] / len, n[1] / len, n[2] / len)
      this.colors.push(color[0], color[1], color[2])
    }
    this.indices.push(base, base + 1, base + 2)
  }

  prism(points: Pt[], z0: number, z1: number, side: number[], top: number[], bottom: number[]) {
    if (points.length < 3 || z1 <= z0) return
    const contour = points.map((p) => new THREE.Vector2(p[0], p[1]))
    let tris: number[][] = []
    try {
      tris = THREE.ShapeUtils.triangulateShape(contour, []) as unknown as number[][]
    } catch {
      tris = []
    }
    if (!tris.length) {
      for (let i = 1; i + 1 < points.length; i++) tris.push([0, i, i + 1])
    }
    for (const t of tris) {
      const a = points[t[0]]
      const b = points[t[1]]
      const c = points[t[2]]
      this.triangle([a[0], a[1], z1], [b[0], b[1], z1], [c[0], c[1], z1], top)
      this.triangle([a[0], a[1], z0], [c[0], c[1], z0], [b[0], b[1], z0], bottom)
    }
    for (let i = 0; i < points.length; i++) {
      const a = points[i]
      const b = points[(i + 1) % points.length]
      this.triangle([a[0], a[1], z0], [b[0], b[1], z0], [b[0], b[1], z1], side)
      this.triangle([a[0], a[1], z0], [b[0], b[1], z1], [a[0], a[1], z1], side)
    }
  }

  cylinder(cx: number, cy: number, r: number, z0: number, z1: number, side: number[], top: number[]) {
    const pts: Pt[] = []
    for (let i = 0; i < 20; i++) {
      const a = Math.PI * 2 * i / 20
      pts.push([cx + Math.cos(a) * r, cy + Math.sin(a) * r])
    }
    this.prism(pts, z0, z1, side, top, side)
  }

  beam(a: Pt, b: Pt, z0: number, z1: number, width: number, color: number[]) {
    const dx = b[0] - a[0]
    const dy = b[1] - a[1]
    const len = Math.hypot(dx, dy)
    if (len < 1) return
    const nx = -dy / len * width / 2
    const ny = dx / len * width / 2
    const pts: Pt[] = [
      [a[0] + nx, a[1] + ny],
      [b[0] + nx, b[1] + ny],
      [b[0] - nx, b[1] - ny],
      [a[0] - nx, a[1] - ny],
    ]
    this.prism(pts, z0, z1, color, color, color)
  }

  box(cx: number, cy: number, size: number, z0: number, z1: number, color: number[]) {
    const h = size / 2
    this.prism([
      [cx - h, cy - h], [cx + h, cy - h], [cx + h, cy + h], [cx - h, cy + h],
    ], z0, z1, color, color, color)
  }
}

type Pt3 = [number, number, number]

const C_WALL = [0.09, 0.16, 0.24]
const C_WALL_TOP = [0.13, 0.22, 0.31]
const C_SLAB = [0.13, 0.22, 0.30]
const C_ACCENT = [0.12, 0.70, 0.82]
const C_ROOF = [0.10, 0.18, 0.25]
const C_STEEL = [0.45, 0.55, 0.62]
const C_EQUIP = [
  [0.86, 0.42, 0.10],
  [0.10, 0.65, 0.52],
  [0.22, 0.45, 0.62],
  [0.72, 0.55, 0.12],
]
const C_PIPE = [0.08, 0.78, 0.95]

export function buildSvg3D(text: string, options: Svg3DOptions): Svg3DResult {
  const { shapes, labels, hasImage } = parseSvg(text)
  if (!shapes.length) {
    throw new Error(hasImage
      ? '这个 SVG 是内嵌图片，请使用矢量 SVG（例如本项目的「线稿」/「彩绘」导出）'
      : '没有读到可用的图形，请确认 SVG 包含 rect / polygon / path 等矢量元素')
  }

  let minX = Infinity
  let minY = Infinity
  let maxX = -Infinity
  let maxY = -Infinity
  for (const s of shapes) {
    for (const p of s.points) {
      minX = Math.min(minX, p[0])
      minY = Math.min(minY, p[1])
      maxX = Math.max(maxX, p[0])
      maxY = Math.max(maxY, p[1])
    }
  }
  if (!Number.isFinite(minX) || maxX <= minX || maxY <= minY) {
    throw new Error('SVG 图形范围为空，无法生成 3D')
  }
  const worldSize = 60000
  const scale = worldSize / Math.max(maxX - minX, maxY - minY)
  const tx = (x: number) => (x - minX) * scale
  const ty = (y: number) => (maxY - y) * scale
  const totalArea = Math.max((maxX - minX) * scale * (maxY - minY) * scale, 1)
  const shapesWorld = shapes.map((s) => ({
    ...s,
    points: s.points.map((p) => [tx(p[0]), ty(p[1])] as Pt),
  }))

  const buildings: { points: Pt[]; floors: number; name: string }[] = []
  const equipment: { points: Pt[]; name: string; circle: boolean }[] = []
  const pipes: { points: Pt[] }[] = []

  for (const s of shapesWorld) {
    const area = s.closed ? polygonArea(s.points) : 0
    const w = Math.max(...s.points.map((p) => p[0])) - Math.min(...s.points.map((p) => p[0]))
    const h = Math.max(...s.points.map((p) => p[1])) - Math.min(...s.points.map((p) => p[1]))
    if (s.role === 'site') continue
    if (s.closed) {
      const isBuilding = s.role === 'building'
        || (s.role !== 'equipment' && area > totalArea * 0.035 && Math.max(w, h) > Math.sqrt(totalArea) * 0.2)
      if (isBuilding) {
        let name = ''
        let inferred: number | null = null
        for (const label of labels) {
          const lp: Pt = [tx(label.x), ty(label.y)]
          if (pointInPolygon(lp, s.points)) {
            name = label.text
            inferred = inferFloors(label.text)
            break
          }
        }
        buildings.push({ points: s.points, floors: inferred ?? options.floors, name: name || `建筑 ${buildings.length + 1}` })
      } else if (s.role !== 'pipe' && area > totalArea * 0.00008) {
        let name = ''
        for (const label of labels) {
          const lp: Pt = [tx(label.x), ty(label.y)]
          if (pointInPolygon(lp, s.points)) { name = label.text; break }
        }
        equipment.push({ points: s.points, name: name || `设备 ${equipment.length + 1}`, circle: s.points.length >= 12 && area > 0 })
      }
    } else if (s.role === 'pipe' || polygonLength(s.points) > Math.sqrt(totalArea) * 0.12) {
      pipes.push({ points: s.points })
    }
  }

  if (!buildings.length) {
    // 没有明确大轮廓时，取最大的几个闭合形状作为建筑，避免整张图被误判成设备
    const closed = shapesWorld.filter((s) => s.closed && s.role !== 'site')
      .sort((a, b) => polygonArea(b.points) - polygonArea(a.points))
    for (const s of closed.slice(0, 2)) {
      buildings.push({ points: s.points, floors: options.floors, name: `建筑 ${buildings.length + 1}` })
    }
  }
  if (!buildings.length) {
    throw new Error('没有检测到闭合的建筑/设备轮廓；请上传含矩形或多边形的 SVG 总平面/工控图')
  }

  const mb = new MeshBuilder()
  const labelsOut: string[] = []
  for (const b of buildings) {
    const floors = Math.min(12, Math.max(1, b.floors))
    const top = floors * options.floorHeight
    for (let f = 0; f < floors; f++) {
      const z0 = f * options.floorHeight
      const z1 = z0 + options.floorHeight - 80
      mb.prism(b.points, z0, z1, C_WALL, C_WALL_TOP, C_WALL)
      const slab = expandPolygon(b.points, 1.035)
      mb.prism(slab, z0, z0 + 80, C_ACCENT, C_SLAB, C_SLAB)
    }
    mb.prism(expandPolygon(b.points, 1.02), top - 40, top + 80, C_ROOF, C_ROOF, C_SLAB)
    for (const p of b.points) mb.box(p[0], p[1], 380, 0, top + 80, C_STEEL)
    labelsOut.push(inferFloors(b.name) !== null ? b.name : `${b.name} · ${floors}F`)
  }

  for (let i = 0; i < equipment.length; i++) {
    const e = equipment[i]
    const base = buildingTopAt(e.points[0], buildings, options.floorHeight) + 80
    const h = options.equipmentHeight
    const color = C_EQUIP[i % C_EQUIP.length]
    if (e.points.length >= 12 && e.circle) {
      const c = centerOf(e.points)
      const r = Math.max(300, Math.sqrt(polygonArea(e.points) / Math.PI))
      mb.cylinder(c[0], c[1], r, base, base + h, color, color.map((v) => Math.min(1, v * 1.18)))
      mb.prism(expandPolygon(e.points, 1.12), base - 40, base, C_STEEL, C_STEEL, C_STEEL)
    } else {
      mb.prism(e.points, base, base + h, color, color.map((v) => Math.min(1, v * 1.15)), C_STEEL)
      mb.prism(expandPolygon(e.points, 1.12), base - 50, base, C_STEEL, C_STEEL, C_STEEL)
    }
    labelsOut.push(e.name)
  }

  for (const pipe of pipes) {
    const z = options.equipmentHeight + 1600
    for (let i = 1; i < pipe.points.length; i++) {
      mb.beam(pipe.points[i - 1], pipe.points[i], z - 50, z + 50, 110, C_PIPE)
    }
    for (const p of pipe.points) {
      mb.box(p[0], p[1], 90, 0, z, C_STEEL)
    }
  }

  if (!mb.positions.length) throw new Error('没有生成任何 3D 几何')
  let bx0 = Infinity
  let by0 = Infinity
  let bz0 = Infinity
  let bx1 = -Infinity
  let by1 = -Infinity
  let bz1 = -Infinity
  for (let i = 0; i < mb.positions.length; i += 3) {
    const x = mb.positions[i]
    const y = mb.positions[i + 1]
    const z = mb.positions[i + 2]
    if (x < bx0) bx0 = x
    if (y < by0) by0 = y
    if (z < bz0) bz0 = z
    if (x > bx1) bx1 = x
    if (y > by1) by1 = y
    if (z > bz1) bz1 = z
  }
  const bbox = [bx0, by0, bz0, bx1, by1, bz1]
  const mesh: MeshPayload = {
    positions: mb.positions,
    normals: mb.normals,
    colors: mb.colors,
    indices: mb.indices,
    vertexCount: mb.positions.length / 3,
    triangleCount: mb.indices.length / 3,
    bbox,
    stats: {
      source: 'svg',
      buildings: buildings.length,
      equipment: equipment.length,
      pipes: pipes.length,
    },
  }
  return {
    mesh,
    stats: {
      buildings: buildings.length,
      equipment: equipment.length,
      pipes: pipes.length,
      triangles: mesh.triangleCount,
    },
    labels: labelsOut.slice(0, 16),
  }
}

function polygonLength(points: Pt[]): number {
  let sum = 0
  for (let i = 1; i < points.length; i++) {
    sum += Math.hypot(points[i][0] - points[i - 1][0], points[i][1] - points[i - 1][1])
  }
  return sum
}

function centerOf(points: Pt[]): Pt {
  return [
    points.reduce((s, p) => s + p[0], 0) / points.length,
    points.reduce((s, p) => s + p[1], 0) / points.length,
  ]
}

function expandPolygon(points: Pt[], factor: number): Pt[] {
  const c = centerOf(points)
  return points.map((p) => [c[0] + (p[0] - c[0]) * factor, c[1] + (p[1] - c[1]) * factor])
}

function buildingTopAt(p: Pt, buildings: { points: Pt[]; floors: number }[], floorHeight: number): number {
  for (const b of buildings) {
    if (pointInPolygon(p, b.points)) return b.floors * floorHeight
  }
  return 0
}
