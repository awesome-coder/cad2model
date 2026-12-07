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
  ground: THREE.Mesh | null
  keyLight: THREE.DirectionalLight
  fillLight: THREE.DirectionalLight
  lightTarget: THREE.Object3D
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
      center.y + size * 0.68,
      center.z - size * 1.55,
    )
    bundle.controls.update()

    // 主光跟随模型范围，阴影相机覆盖整个体量
    bundle.lightTarget.position.copy(center)
    bundle.keyLight.position.set(
      center.x + size * 1.35,
      center.y + size * 1.55,
      center.z - size * 1.5,
    )
    bundle.fillLight.position.set(
      center.x - size * 1.1,
      center.y + size * 0.65,
      center.z + size * 1.2,
    )
    const shadowCam = bundle.keyLight.shadow.camera
    shadowCam.left = -size * 1.25
    shadowCam.right = size * 1.25
    shadowCam.top = size * 1.25
    shadowCam.bottom = -size * 1.25
    shadowCam.near = size * 0.01
    shadowCam.far = size * 6
    shadowCam.updateProjectionMatrix()
    bundle.keyLight.shadow.bias = -0.0002
    bundle.keyLight.shadow.normalBias = Math.max(size * 0.0004, 0.01)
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
    renderer.shadowMap.enabled = true
    renderer.shadowMap.type = THREE.PCFSoftShadowMap
    renderer.toneMapping = THREE.ACESFilmicToneMapping
    renderer.toneMappingExposure = 1.0
    renderer.outputColorSpace = THREE.SRGBColorSpace
    host.appendChild(renderer.domElement)

    const controls = new OrbitControls(camera, renderer.domElement)
    controls.enableDamping = true
    controls.dampingFactor = 0.09
    controls.maxPolarAngle = Math.PI * 0.495
    controls.screenSpacePanning = true

    scene.add(new THREE.HemisphereLight(0xeef4ff, 0x1a222b, 1.35))
    const lightTarget = new THREE.Object3D()
    scene.add(lightTarget)

    const keyLight = new THREE.DirectionalLight(0xfff0dc, 2.65)
    keyLight.castShadow = true
    keyLight.shadow.mapSize.set(2048, 2048)
    keyLight.shadow.radius = 4
    keyLight.target = lightTarget
    scene.add(keyLight)

    const fillLight = new THREE.DirectionalLight(0x9bb8ff, 0.4)
    fillLight.target = lightTarget
    scene.add(fillLight)

    const group = new THREE.Group()
    scene.add(group)

    const bundle: Bundle = {
      scene,
      camera,
      renderer,
      controls,
      group,
      grid: null,
      ground: null,
      keyLight,
      fillLight,
      lightTarget,
    }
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
      if (bundle.ground) {
        bundle.scene.remove(bundle.ground)
        disposeObject(bundle.ground)
        bundle.ground = null
      }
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
    if (bundle.ground) {
      bundle.scene.remove(bundle.ground)
      disposeObject(bundle.ground)
      bundle.ground = null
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
      roughness: 0.9,
      metalness: 0.02,
      side: THREE.DoubleSide,
      flatShading: true,
      wireframe,
    })
    materialRef.current = material
    const model = new THREE.Mesh(geometry, material)
    model.castShadow = true
    model.receiveShadow = true
    bundle.group.add(model)

    if (mesh.bbox) {
      bboxRef.current = mesh.bbox
      const [minX, minY, minZ, maxX, maxY] = mesh.bbox
      const cx = (minX + maxX) / 2
      const cy = (minY + maxY) / 2
      const size = Math.max(maxX - minX, maxY - minY, 1)

      // 地面承接阴影，避免模型“悬空”，同时保留很淡的网格作为尺度参考
      const groundGeo = new THREE.PlaneGeometry(size * 3.2, size * 3.2)
      // 只用阴影承接面：保持深色背景，不额外铺一块亮色地面
      const groundMat = new THREE.ShadowMaterial({
        color: 0x000000,
        opacity: 0.5,
        transparent: true,
        depthWrite: false,
      })
      const ground = new THREE.Mesh(groundGeo, groundMat)
      ground.rotation.x = -Math.PI / 2
      ground.position.set(cx, minZ - Math.max(size * 0.002, 0.01), -cy)
      ground.receiveShadow = true
      bundle.scene.add(ground)
      bundle.ground = ground

      const grid = new THREE.GridHelper(size * 3, 40, 0x395064, 0x20303c)
      grid.position.set(cx, minZ, -cy)
      const gridMaterial = grid.material as THREE.LineBasicMaterial
      gridMaterial.transparent = true
      gridMaterial.opacity = 0.35
      gridMaterial.depthWrite = false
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
      {mesh && (
        <div className="viewer-legend">
          <span><i style={{ background: '#e8e5de' }} />内墙</span>
          <span><i style={{ background: '#dbd9d1' }} />外墙</span>
          <span><i style={{ background: '#ccc9c2' }} />楼板</span>
          <span><i style={{ background: '#0a1a24' }} />玻璃</span>
          <span><i style={{ background: '#212428' }} />窗框</span>
          <span><i style={{ background: '#54301c' }} />门</span>
          <span><i style={{ background: '#421717' }} />柱/基座</span>
        </div>
      )}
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
