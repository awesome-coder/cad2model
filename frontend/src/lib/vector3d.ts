import * as THREE from 'three'
import type { MeshPayload } from './types'

interface FaceInfo {
  nx: number
  ny: number
  nz: number
  front: boolean
}

interface EdgeInfo {
  a: number
  b: number
  faces: FaceInfo[]
}

/**
 * 把已生成的 3D 网格投影成纯矢量 2D 线稿。
 *
 * - 只保留轮廓 / 折角边，过滤掉三角化产生的平面内部对角线；
 * - 用软件深度缓冲做隐藏线消除，只输出当前相机方向可见的线段；
 * - 输出单条 `<path>`，白底深灰线，文件比逐三角面输出小很多。
 */
export function buildVectorSvg(
  mesh: MeshPayload,
  camera: THREE.PerspectiveCamera,
  width: number,
  height: number,
): string {
  const body = buildVectorPath(mesh, camera, width, height)
  return [
    '<?xml version="1.0" encoding="UTF-8"?>',
    `<svg xmlns="http://www.w3.org/2000/svg" width="${width}" height="${height}" viewBox="0 0 ${width} ${height}">`,
    '<title>CAD2Model 3D 矢量线稿</title>',
    `<path d="${body}" fill="none" stroke="#2f3a45" stroke-width="1.1" stroke-linecap="round" stroke-linejoin="round"/>`,
    '</svg>',
  ].join('\n')
}

/**
 * 纯矢量彩色立体图：把 3D 网格的可见三角面按画家算法从远到近填充，
 * 用面法线做简单明暗，保留 3D 渲染的体块/材质颜色，但不是图片。
 */
export function buildShadedVectorSvg(
  mesh: MeshPayload,
  camera: THREE.PerspectiveCamera,
  width: number,
  height: number,
): string {
  camera.updateMatrixWorld()
  camera.updateProjectionMatrix()

  const pos = mesh.positions
  const colors = mesh.colors
  const indices = mesh.indices
  const triCount = Math.floor(indices.length / 3)
  const p = new THREE.Vector4()
  const a = new THREE.Vector3()
  const b = new THREE.Vector3()
  const c = new THREE.Vector3()
  const ab = new THREE.Vector3()
  const ac = new THREE.Vector3()
  const normal = new THREE.Vector3()
  const light = new THREE.Vector3(0.35, 0.85, 0.45).normalize()
  const faces: { points: string; fill: string; depth: number }[] = []

  const project = (i: number) => {
    p.set(pos[i * 3], pos[i * 3 + 2], -pos[i * 3 + 1], 1)
      .applyMatrix4(camera.matrixWorldInverse)
      .applyMatrix4(camera.projectionMatrix)
    if (p.w <= 1e-9) return null
    return {
      x: (p.x / p.w * 0.5 + 0.5) * width,
      y: (-p.y / p.w * 0.5 + 0.5) * height,
      invW: 1 / p.w,
    }
  }

  for (let t = 0; t < triCount; t++) {
    const ia = indices[t * 3]
    const ib = indices[t * 3 + 1]
    const ic = indices[t * 3 + 2]
    const pa = project(ia)
    const pb = project(ib)
    const pc = project(ic)
    if (!pa || !pb || !pc) continue
    const area = (pb.x - pa.x) * (pc.y - pa.y) - (pc.x - pa.x) * (pb.y - pa.y)
    if (Math.abs(area) < 1e-7) continue

    a.set(pos[ia * 3], pos[ia * 3 + 2], -pos[ia * 3 + 1])
    b.set(pos[ib * 3], pos[ib * 3 + 2], -pos[ib * 3 + 1])
    c.set(pos[ic * 3], pos[ic * 3 + 2], -pos[ic * 3 + 1])
    ab.subVectors(b, a)
    ac.subVectors(c, a)
    normal.crossVectors(ab, ac)
    if (normal.lengthSq() < 1e-12) continue
    normal.normalize()
    const center = new THREE.Vector3().copy(a).add(b).add(c).multiplyScalar(1 / 3)
    // 背面剔除：避免墙/楼板的背面在画家算法里覆盖近处表面
    if (normal.dot(new THREE.Vector3().copy(camera.position).sub(center)) <= 0) continue

    const shade = 0.86 + 0.14 * Math.abs(normal.dot(light))
    let r = (colors[ia * 3] + colors[ib * 3] + colors[ic * 3]) / 3
    let g = (colors[ia * 3 + 1] + colors[ib * 3 + 1] + colors[ic * 3 + 1]) / 3
    let bl = (colors[ia * 3 + 2] + colors[ib * 3 + 2] + colors[ic * 3 + 2]) / 3
    r = Math.max(0, Math.min(1, r * shade))
    g = Math.max(0, Math.min(1, g * shade))
    bl = Math.max(0, Math.min(1, bl * shade))
    const fill = `rgb(${Math.round(r * 255)},${Math.round(g * 255)},${Math.round(bl * 255)})`
    const points = `${pa.x.toFixed(1)},${pa.y.toFixed(1)} ${pb.x.toFixed(1)},${pb.y.toFixed(1)} ${pc.x.toFixed(1)},${pc.y.toFixed(1)}`
    faces.push({ points, fill, depth: (pa.invW + pb.invW + pc.invW) / 3 })
  }

  // 远的面先画，近的面后画完成遮挡
  faces.sort((x, y) => x.depth - y.depth)
  const body = faces
    .map((f) => `<polygon points="${f.points}" fill="${f.fill}" stroke="${f.fill}" stroke-width="0.45"/>`)
    .join('')
  // 彩色面 + 可见轮廓线，避免纯色块缺少立体边界
  const outline = buildVectorPath(mesh, camera, width, height)

  return [
    '<?xml version="1.0" encoding="UTF-8"?>',
    `<svg xmlns="http://www.w3.org/2000/svg" width="${width}" height="${height}" viewBox="0 0 ${width} ${height}">`,
    '<title>CAD2Model 3D 彩色矢量图</title>',
    body,
    `<path d="${outline}" fill="none" stroke="#263039" stroke-width="0.9" stroke-linecap="round" stroke-linejoin="round"/>`,
    '</svg>',
  ].join('\n')
}

function buildVectorPath(
  mesh: MeshPayload,
  camera: THREE.PerspectiveCamera,
  width: number,
  height: number,
): string {

  const vertexCount = mesh.vertexCount
  const pos = mesh.positions
  const indexMap = new Int32Array(vertexCount)
  const wx: number[] = []
  const wy: number[] = []
  const wz: number[] = []
  const keyToIndex = new Map<string, number>()

  // 网格顶点是按三角面展开的，先按坐标合并，才能找到共享边
  for (let i = 0; i < vertexCount; i++) {
    const x = pos[i * 3]
    const y = pos[i * 3 + 1]
    const z = pos[i * 3 + 2]
    const key = `${Math.round(x * 10)},${Math.round(y * 10)},${Math.round(z * 10)}`
    let id = keyToIndex.get(key)
    if (id === undefined) {
      id = wx.length
      keyToIndex.set(key, id)
      wx.push(x)
      wy.push(y)
      wz.push(z)
    }
    indexMap[i] = id
  }

  const n = wx.length
  const sx = new Float32Array(n)
  const sy = new Float32Array(n)
  const invW = new Float32Array(n)
  const p = new THREE.Vector4()
  for (let i = 0; i < n; i++) {
    // DXF 是 Z-up，three.js 是 Y-up
    p.set(wx[i], wz[i], -wy[i], 1)
      .applyMatrix4(camera.matrixWorldInverse)
      .applyMatrix4(camera.projectionMatrix)
    if (p.w <= 1e-9) {
      invW[i] = 0
      continue
    }
    invW[i] = 1 / p.w
    sx[i] = (p.x / p.w * 0.5 + 0.5) * width
    sy[i] = (-p.y / p.w * 0.5 + 0.5) * height
  }

  const depth = new Float32Array(width * height)
  const edges = new Map<string, EdgeInfo>()
  const indices = mesh.indices
  const triCount = Math.floor(indices.length / 3)
  const ax = new THREE.Vector3()
  const bx = new THREE.Vector3()
  const cx = new THREE.Vector3()
  const ab = new THREE.Vector3()
  const ac = new THREE.Vector3()
  const normal = new THREE.Vector3()
  const center = new THREE.Vector3()
  const eye = new THREE.Vector3()

  const addEdge = (a: number, b: number, face: FaceInfo) => {
    const lo = Math.min(a, b)
    const hi = Math.max(a, b)
    const key = `${lo},${hi}`
    let edge = edges.get(key)
    if (!edge) {
      edge = { a: lo, b: hi, faces: [] }
      edges.set(key, edge)
    }
    if (edge.faces.length < 4) edge.faces.push(face)
  }

  for (let t = 0; t < triCount; t++) {
    const ia = indexMap[indices[t * 3]]
    const ib = indexMap[indices[t * 3 + 1]]
    const ic = indexMap[indices[t * 3 + 2]]
    if (ia === ib || ib === ic || ia === ic) continue
    if (invW[ia] <= 0 || invW[ib] <= 0 || invW[ic] <= 0) continue

    ax.set(wx[ia], wz[ia], -wy[ia])
    bx.set(wx[ib], wz[ib], -wy[ib])
    cx.set(wx[ic], wz[ic], -wy[ic])
    ab.subVectors(bx, ax)
    ac.subVectors(cx, ax)
    normal.crossVectors(ab, ac)
    if (normal.lengthSq() < 1e-12) continue
    normal.normalize()
    center.copy(ax).add(bx).add(cx).multiplyScalar(1 / 3)
    eye.copy(camera.position).sub(center)
    const front = normal.dot(eye) > 0

    const face: FaceInfo = { nx: normal.x, ny: normal.y, nz: normal.z, front }
    addEdge(ia, ib, face)
    addEdge(ib, ic, face)
    addEdge(ic, ia, face)

    // 深度缓冲：所有表面都参与，最近的面获胜（背面会自动被前面挡住）
    const x1 = sx[ia], y1 = sy[ia], z1 = invW[ia]
    const x2 = sx[ib], y2 = sy[ib], z2 = invW[ib]
    const x3 = sx[ic], y3 = sy[ic], z3 = invW[ic]
    const minX = Math.max(0, Math.floor(Math.min(x1, x2, x3)))
    const maxX = Math.min(width - 1, Math.ceil(Math.max(x1, x2, x3)))
    const minY = Math.max(0, Math.floor(Math.min(y1, y2, y3)))
    const maxY = Math.min(height - 1, Math.ceil(Math.max(y1, y2, y3)))
    if (minX > maxX || minY > maxY) continue
    const area = (x2 - x1) * (y3 - y1) - (x3 - x1) * (y2 - y1)
    if (Math.abs(area) < 1e-9) continue

    for (let y = minY; y <= maxY; y++) {
      const py = y + 0.5
      for (let x = minX; x <= maxX; x++) {
        const px = x + 0.5
        const w1 = ((y2 - y3) * (px - x3) + (x3 - x2) * (py - y3)) / area
        const w2 = ((y3 - y1) * (px - x3) + (x1 - x3) * (py - y3)) / area
        const w3 = 1 - w1 - w2
        if (w1 < -0.001 || w2 < -0.001 || w3 < -0.001) continue
        const z = w1 * z1 + w2 * z2 + w3 * z3
        const at = y * width + x
        if (z > depth[at]) depth[at] = z
      }
    }
  }

  // 只画轮廓 / 折角边：相邻面法线差超过阈值，或一面朝前一面朝后
  const cosLimit = Math.cos(THREE.MathUtils.degToRad(28))
  const visibleEdges: EdgeInfo[] = []
  for (const edge of edges.values()) {
    if (edge.faces.length === 1) {
      visibleEdges.push(edge)
      continue
    }
    let keep = false
    for (let i = 0; i < edge.faces.length && !keep; i++) {
      for (let j = i + 1; j < edge.faces.length; j++) {
        const a = edge.faces[i]
        const b = edge.faces[j]
        if (a.front !== b.front) {
          keep = true
          break
        }
        if (a.nx * b.nx + a.ny * b.ny + a.nz * b.nz < cosLimit) {
          keep = true
          break
        }
      }
    }
    if (keep) visibleEdges.push(edge)
  }

  const path: string[] = []
  let segments = 0
  outer:
  for (const edge of visibleEdges) {
    const ia = edge.a
    const ib = edge.b
    if (invW[ia] <= 0 || invW[ib] <= 0) continue
    const x1 = sx[ia], y1 = sy[ia], z1 = invW[ia]
    const x2 = sx[ib], y2 = sy[ib], z2 = invW[ib]
    const length = Math.hypot(x2 - x1, y2 - y1)
    if (length < 0.5) continue
    const steps = Math.min(180, Math.max(2, Math.ceil(length / 2)))
    let runStart = -1
    let prevT = 0

    const emit = (t0: number, t1: number) => {
      if (t1 - t0 < 1e-5) return
      const ax0 = x1 + (x2 - x1) * t0
      const ay0 = y1 + (y2 - y1) * t0
      const ax1 = x1 + (x2 - x1) * t1
      const ay1 = y1 + (y2 - y1) * t1
      if (Math.hypot(ax1 - ax0, ay1 - ay0) < 0.5) return
      path.push(`M${ax0.toFixed(1)} ${ay0.toFixed(1)}L${ax1.toFixed(1)} ${ay1.toFixed(1)}`)
      segments++
    }

    for (let k = 0; k <= steps; k++) {
      const t = k / steps
      const px = x1 + (x2 - x1) * t
      const py = y1 + (y2 - y1) * t
      let visible = false
      const ix = Math.floor(px)
      const iy = Math.floor(py)
      if (ix >= 0 && ix < width && iy >= 0 && iy < height) {
        // 3×3 取最近深度，避免线段正好落在像素边界时出现虚线状漏采样
        let d = 0
        for (let oy = -1; oy <= 1; oy++) {
          const yy = iy + oy
          if (yy < 0 || yy >= height) continue
          for (let ox = -1; ox <= 1; ox++) {
            const xx = ix + ox
            if (xx < 0 || xx >= width) continue
            const v = depth[yy * width + xx]
            if (v > d) d = v
          }
        }
        const z = z1 + (z2 - z1) * t
        visible = d > 0 && z >= d - Math.max(d * 0.01, 1e-7)
      }
      if (visible && runStart < 0) runStart = prevT
      if (!visible && runStart >= 0) {
        emit(runStart, prevT)
        runStart = -1
        if (segments >= 60000) break outer
      }
      prevT = t
    }
    if (runStart >= 0) {
      emit(runStart, 1)
      if (segments >= 60000) break
    }
  }

  return path.join('')
}
