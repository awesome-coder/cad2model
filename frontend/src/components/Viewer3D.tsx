import { useEffect, useRef } from 'react'
import * as THREE from 'three'
import { OrbitControls } from 'three/examples/jsm/controls/OrbitControls.js'
import type { MeshPayload } from '../lib/types'

interface Props {
  mesh: MeshPayload | null
  loading: boolean
  wireframe: boolean
  /** 尚无网格时的占位提示 */
  emptyText?: string
}

interface Bundle {
  scene: THREE.Scene
  camera: THREE.PerspectiveCamera
  renderer: THREE.WebGLRenderer
  controls: OrbitControls
  group: THREE.Group
  grid: THREE.GridHelper | null
}

function disposeObject(root: THREE.Object3D) {
  root.traverse((obj) => {
    const mesh = obj as THREE.Mesh
    if (mesh.geometry) mesh.geometry.dispose()
    const material = mesh.material as THREE.Material | THREE.Material[] | undefined
    if (Array.isArray(material)) material.forEach((m) => m.dispose())
    else material?.dispose()
  })
}

export default function Viewer3D({ mesh, loading, wireframe, emptyText }: Props) {
  const hostRef = useRef<HTMLDivElement>(null)
  const bundleRef = useRef<Bundle | null>(null)
  const materialRef = useRef<THREE.MeshStandardMaterial | null>(null)
  const bboxRef = useRef<number[] | null>(null)

  const frame = (bbox: number[]) => {
    const bundle = bundleRef.current
    if (!bundle) return
    const [minX, minY, minZ, maxX, maxY, maxZ] = bbox
    const cx = (minX + maxX) / 2
    const cy = (minY + maxY) / 2
    const cz = (minZ + maxZ) / 2
    const size = Math.max(maxX - minX, maxY - minY, maxZ - minZ, 1)
    const center = new THREE.Vector3(cx, cz, -cy)
    bundle.camera.near = Math.max(size / 4000, 0.01)
    bundle.camera.far = size * 60
    bundle.camera.updateProjectionMatrix()
    bundle.controls.target.copy(center)
    bundle.camera.position.set(
      center.x + size * 1.15,
      center.y + size * 0.78,
      center.z - size * 1.5,
    )
    bundle.controls.update()
  }

  // ---- 初始化场景（只执行一次）
  useEffect(() => {
    const host = hostRef.current
    if (!host) return

    const scene = new THREE.Scene()
    scene.background = new THREE.Color('#0b1016')

    const camera = new THREE.PerspectiveCamera(45, 1, 1, 100000)
    camera.position.set(8000, 7000, 10000)

    const renderer = new THREE.WebGLRenderer({ antialias: true })
    renderer.setPixelRatio(Math.min(window.devicePixelRatio || 1, 2))
    renderer.setSize(host.clientWidth || 1, host.clientHeight || 1)
    host.appendChild(renderer.domElement)

    const controls = new OrbitControls(camera, renderer.domElement)
    controls.enableDamping = true
    controls.dampingFactor = 0.09
    controls.maxPolarAngle = Math.PI * 0.495
    controls.screenSpacePanning = true

    scene.add(new THREE.HemisphereLight(0xffffff, 0x27313c, 2.2))
    const key = new THREE.DirectionalLight(0xffffff, 2.4)
    key.position.set(6000, 12000, 8000)
    scene.add(key)
    const fill = new THREE.DirectionalLight(0x8ab4ff, 0.9)
    fill.position.set(-9000, 6000, -7000)
    scene.add(fill)

    const group = new THREE.Group()
    scene.add(group)

    const bundle: Bundle = { scene, camera, renderer, controls, group, grid: null }
    bundleRef.current = bundle

    let raf = 0
    const tick = () => {
      controls.update()
      renderer.render(scene, camera)
      raf = requestAnimationFrame(tick)
    }
    tick()

    const resize = () => {
      const w = host.clientWidth || 1
      const h = host.clientHeight || 1
      camera.aspect = w / h
      camera.updateProjectionMatrix()
      renderer.setSize(w, h)
    }
    resize()
    const ro = new ResizeObserver(resize)
    ro.observe(host)

    return () => {
      cancelAnimationFrame(raf)
      ro.disconnect()
      disposeObject(group)
      controls.dispose()
      renderer.dispose()
      if (renderer.domElement.parentElement === host) host.removeChild(renderer.domElement)
      bundleRef.current = null
      materialRef.current = null
    }
  }, [])

  // ---- 网格更新
  useEffect(() => {
    const bundle = bundleRef.current
    if (!bundle) return

    while (bundle.group.children.length) {
      const child = bundle.group.children[0]
      bundle.group.remove(child)
      disposeObject(child)
    }
    if (bundle.grid) {
      bundle.scene.remove(bundle.grid)
      bundle.grid.geometry.dispose()
      bundle.grid = null
    }
    materialRef.current = null
    if (!mesh || mesh.vertexCount === 0) return

    const n = mesh.vertexCount
    const pos = new Float32Array(n * 3)
    const nor = new Float32Array(n * 3)
    const col = new Float32Array(n * 3)
    // DXF 为 Z-up，three.js 为 Y-up： (x, y, z) -> (x, z, -y)
    for (let i = 0; i < n; i++) {
      pos[i * 3] = mesh.positions[i * 3]
      pos[i * 3 + 1] = mesh.positions[i * 3 + 2]
      pos[i * 3 + 2] = -mesh.positions[i * 3 + 1]
      nor[i * 3] = mesh.normals[i * 3]
      nor[i * 3 + 1] = mesh.normals[i * 3 + 2]
      nor[i * 3 + 2] = -mesh.normals[i * 3 + 1]
      col[i * 3] = mesh.colors[i * 3]
      col[i * 3 + 1] = mesh.colors[i * 3 + 1]
      col[i * 3 + 2] = mesh.colors[i * 3 + 2]
    }

    const geometry = new THREE.BufferGeometry()
    geometry.setAttribute('position', new THREE.BufferAttribute(pos, 3))
    geometry.setAttribute('normal', new THREE.BufferAttribute(nor, 3))
    geometry.setAttribute('color', new THREE.BufferAttribute(col, 3))
    geometry.setIndex(new THREE.BufferAttribute(new Uint32Array(mesh.indices), 1))
    geometry.computeBoundingBox()
    geometry.computeBoundingSphere()

    const material = new THREE.MeshStandardMaterial({
      vertexColors: true,
      roughness: 0.82,
      metalness: 0.04,
      side: THREE.DoubleSide,
      flatShading: true,
      wireframe,
    })
    materialRef.current = material
    bundle.group.add(new THREE.Mesh(geometry, material))

    if (mesh.bbox) {
      bboxRef.current = mesh.bbox
      const [minX, minY, minZ, maxX, maxY] = mesh.bbox
      const cx = (minX + maxX) / 2
      const cy = (minY + maxY) / 2
      const size = Math.max(maxX - minX, maxY - minY, 1)
      const grid = new THREE.GridHelper(size * 3, 30, 0x33475b, 0x1e2b36)
      grid.position.set(cx, minZ, -cy)
      bundle.scene.add(grid)
      bundle.grid = grid
      frame(mesh.bbox)
    }
  }, [mesh])

  useEffect(() => {
    if (materialRef.current) materialRef.current.wireframe = wireframe
  }, [wireframe])

  return (
    <div className="viewer viewer-3d" ref={hostRef}>
      <div className="viewer-toolbar">
        <button
          type="button"
          title="重置视角"
          onClick={() => {
            if (bboxRef.current) frame(bboxRef.current)
          }}
        >
          ⤢
        </button>
      </div>
      {loading && <div className="viewer-badge">正在生成三维模型…</div>}
      {!loading && mesh && (
        <div className="viewer-badge">
          {mesh.triangleCount.toLocaleString()} 三角面 · 左键旋转 / 右键平移 / 滚轮缩放
        </div>
      )}
      {!loading && !mesh && (
        <div className="viewer-empty">{emptyText ?? '上传图纸后在此查看三维模型'}</div>
      )}
    </div>
  )
}
