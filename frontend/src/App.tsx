import { useCallback, useEffect, useMemo, useState } from 'react'
import LayerPanel from './components/LayerPanel'
import SheetPanel from './components/SheetPanel'
import UploadPanel from './components/UploadPanel'
import Svg3DModal from './components/Svg3DModal'
import Viewer2D from './components/Viewer2D'
import Viewer3D from './components/Viewer3D'
import { exportUrl, fetchMesh, fetchSheets, loadDemo, uploadCad } from './lib/api'
import type { CadEntity, MeshPayload, ParseResult, Region, SheetListDto, SheetMode } from './lib/types'

type ViewMode = 'split' | '2d' | '3d'

function fmtLength(mm: number): string {
  if (mm >= 1000) return `${(mm / 1000).toFixed(1)} m`
  return `${Math.round(mm).toLocaleString()} mm`
}

/** 建筑结构/门窗图层：默认只显示这些，MEP、家具、标注等图层按需打开。 */
function isArchLayer(name: string): boolean {
  return /WALL|墙|DOOR|门|WINDOW|窗|COLUMN|柱|STAIR|楼梯|SLAB|楼板|RAIL|栏杆|^TEXT$/i.test(name)
}

/** 优先用 WALL/墙 图层的范围做初始视图，避免少量远离主图的家具/标注把画布撑到几十公里。 */
function wallViewBBox(entities: CadEntity[]): number[] | null {
  const primary = entities.filter((e) => /^(A-|S-)?WALL/i.test((e.layer ?? '').trim()))
  // 优先只认 A-WALL / S-WALL / WALL 这类结构墙层；幕墙、隔墙造型等图层常有远离主图的装饰线
  const list = primary.length >= 5 ? primary : entities.filter((e) => /WALL|墙/i.test(e.layer))
  let minX = Infinity
  let minY = Infinity
  let maxX = -Infinity
  let maxY = -Infinity
  let count = 0
  for (const e of list) {
    for (const p of e.points) {
      if (!Number.isFinite(p[0]) || !Number.isFinite(p[1])) continue
      minX = Math.min(minX, p[0])
      minY = Math.min(minY, p[1])
      maxX = Math.max(maxX, p[0])
      maxY = Math.max(maxY, p[1])
      count++
    }
    if (e.radius && e.points.length) {
      const c = e.points[0]
      minX = Math.min(minX, c[0] - e.radius)
      minY = Math.min(minY, c[1] - e.radius)
      maxX = Math.max(maxX, c[0] + e.radius)
      maxY = Math.max(maxY, c[1] + e.radius)
    }
  }
  if (count < 5 || maxX <= minX || maxY <= minY) return null
  const padX = (maxX - minX) * 0.03
  const padY = (maxY - minY) * 0.03
  return [minX - padX, minY - padY, maxX + padX, maxY + padY]
}

export default function App() {
  const [result, setResult] = useState<ParseResult | null>(null)
  const [hidden, setHidden] = useState<Set<string>>(new Set())
  const [height, setHeight] = useState(3000)
  const [thickness, setThickness] = useState(240)
  const [baseElevation, setBaseElevation] = useState(0)
  const [floors, setFloors] = useState(1)
  const [slabThickness, setSlabThickness] = useState(200)
  const [mode, setMode] = useState<ViewMode>('split')
  const [wireframe, setWireframe] = useState(false)
  const [mesh, setMesh] = useState<MeshPayload | null>(null)
  const [meshLoading, setMeshLoading] = useState(false)
  // 三维只拉伸用户在 2D 上框选的范围；null 表示整张图纸
  const [region, setRegion] = useState<Region | null>(null)
  const [selecting, setSelecting] = useState(false)
  // 默认不整图建模：用户显式点「整图转 3D」才转换全部图元
  const [buildAll, setBuildAll] = useState(false)
  const [busy, setBusy] = useState(false)
  const [progress, setProgress] = useState<number | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [cursor, setCursor] = useState<{ x: number; y: number } | null>(null)
  const [svg3dOpen, setSvg3dOpen] = useState(false)

  // 图纸拆分
  const [sheetBundle, setSheetBundle] = useState<SheetListDto | null>(null)
  const [activeSheet, setActiveSheet] = useState<string | null>(null)
  const [requestedMode, setRequestedMode] = useState<SheetMode>('auto')
  const [effectiveMode, setEffectiveMode] = useState('auto')
  const [sheetNotice, setSheetNotice] = useState('')
  const [sheetsLoading, setSheetsLoading] = useState(false)

  const accept = useCallback((r: ParseResult) => {
    setResult(r)
    // CAD 文件里关闭/冻结的图层默认隐藏；有明确建筑图层时也只显示建筑层，
    // 与 CAD 快速看图里看到的「干净平面」保持一致，其他图层可在图层面板打开。
    const archLayers = r.layers.filter((l) => isArchLayer(l.name))
    const archEntities = archLayers.reduce((sum, l) => sum + l.entityCount, 0)
    const onlyArchitecture = archLayers.length >= 2 && archEntities >= 5
    setHidden(
      new Set(
        r.layers
          .filter((l) => l.frozen || (onlyArchitecture && !isArchLayer(l.name)))
          .map((l) => l.name),
      ),
    )
    setMesh(null)
    setError(null)
    setSheetBundle(null)
    setActiveSheet(null)
    setRequestedMode('auto')
    setEffectiveMode(r.sheetMode ?? 'auto')
    setSheetNotice(r.sheetNotice ?? '')
    setRegion(null)
    setSelecting(false)
    setBuildAll(false)
  }, [])

  const handleUpload = useCallback(
    async (file: File) => {
      setBusy(true)
      setProgress(0)
      setError(null)
      try {
        accept(await uploadCad(file, setProgress))
      } catch (e) {
        setError((e as Error).message)
      } finally {
        setBusy(false)
        setProgress(null)
      }
    },
    [accept],
  )

  const handleDemo = useCallback(async () => {
    setBusy(true)
    setError(null)
    try {
      accept(await loadDemo())
    } catch (e) {
      setError((e as Error).message)
    } finally {
      setBusy(false)
    }
  }, [accept])

  // 支持 ?demo=1 直接打开示例（便于分享/演示）
  useEffect(() => {
    if (new URLSearchParams(window.location.search).get('demo') === '1') {
      void handleDemo()
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [])

  // 解析完成 / 切换拆分方式后，取回每张图纸的 2D 图元（前端切换图纸不再发请求）
  useEffect(() => {
    if (!result) {
      setSheetBundle(null)
      return
    }
    let cancelled = false
    setSheetsLoading(true)
    fetchSheets(result.jobId, requestedMode)
      .then((bundle) => {
        if (cancelled) return
        setSheetBundle(bundle)
        setEffectiveMode(bundle.mode)
        setSheetNotice(bundle.notice)
        setActiveSheet((prev) =>
          prev === null || bundle.sheets.some((s) => s.id === prev) ? prev : null,
        )
      })
      .catch((e) => {
        if (!cancelled) setError((e as Error).message)
      })
      .finally(() => {
        if (!cancelled) setSheetsLoading(false)
      })
    return () => {
      cancelled = true
    }
  }, [result, requestedMode])

  // 切换图纸 / 拆分方式后坐标体系变了，旧的框选区域随之失效
  useEffect(() => {
    setRegion(null)
    setSelecting(false)
    setBuildAll(false)
  }, [activeSheet, requestedMode])

  // 切换到纯三维视图时退出框选模式，避免回到二维还在拉框
  useEffect(() => {
    if (mode === '3d') setSelecting(false)
  }, [mode])

  const currentSheet = sheetBundle?.sheets.find((s) => s.id === activeSheet) ?? null
  const displayEntities = currentSheet ? currentSheet.entities : result?.entities ?? []
  const displayLayers = currentSheet ? currentSheet.layers : result?.layers ?? []
  const displayBbox = currentSheet ? currentSheet.bbox : result?.bbox ?? null
  const fitBBox = useMemo(() => wallViewBBox(displayEntities) ?? displayBbox, [displayEntities, displayBbox])
  const displayTotal = currentSheet
    ? currentSheet.entityCount
    : result?.totalEntities ?? result?.entities.length ?? 0
  const displayLabel = currentSheet ? currentSheet.name : '全部图纸'
  const previewCount = displayEntities.length

  // 总览（未选中某张图纸）时，在 2D 画面上标出每张图纸的边界与编号
  const sheetFrames = useMemo(() => {
    if (activeSheet !== null || !sheetBundle || sheetBundle.sheets.length <= 1) return undefined
    return sheetBundle.sheets.map((s) => ({ bbox: s.bbox, label: s.name }))
  }, [activeSheet, sheetBundle])

  const visibleLayers = useMemo(
    () => displayLayers.filter((l) => !hidden.has(l.name)).map((l) => l.name),
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [displayLayers, hidden],
  )
  const layersKey = visibleLayers.join('|')
  const regionKey = region ? region.join(',') : ''

  // 参数 / 图层 / 当前图纸 / 框选区域变化 -> 重新拉伸（防抖）
  useEffect(() => {
    // 默认只转 2D；没有框选区域、也没有显式选择「整图转 3D」时不生成网格
    if (!result || (!region && !buildAll)) {
      setMesh(null)
      setMeshLoading(false)
      return
    }
    if (visibleLayers.length === 0) {
      setMesh(null)
      setMeshLoading(false)
      return
    }
    let cancelled = false
    setMeshLoading(true)
    const timer = window.setTimeout(async () => {
      try {
        const payload = await fetchMesh(result.jobId, {
          height,
          thickness,
          baseElevation,
          floors,
          slabThickness,
          layers: visibleLayers,
          sheetId: activeSheet,
          region,
        })
        if (!cancelled) {
          setMesh(payload)
          setError(null)
        }
      } catch (e) {
        if (!cancelled) {
          setMesh(null)
          setError((e as Error).message)
        }
      } finally {
        if (!cancelled) setMeshLoading(false)
      }
    }, 260)
    return () => {
      cancelled = true
      window.clearTimeout(timer)
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [result, height, thickness, baseElevation, layersKey, activeSheet, requestedMode, regionKey, buildAll, floors, slabThickness])

  const toggleLayer = (name: string) => {
    setHidden((prev) => {
      const next = new Set(prev)
      if (next.has(name)) next.delete(name)
      else next.add(name)
      return next
    })
  }

  const isolateLayer = (name: string) => {
    setHidden(new Set(displayLayers.filter((l) => l.name !== name).map((l) => l.name)))
  }

  const totalEntities = result?.totalEntities ?? result?.entities.length ?? 0
  const sampled = displayTotal > previewCount
  const stats = result
    ? [
        ['文件', result.fileName],
        ['格式', result.format],
        ['单位', `${result.unitName} × ${result.unitToMm}`],
        ['图元', sampled ? `${displayTotal.toLocaleString()}（预览 ${previewCount.toLocaleString()}）` : displayTotal.toLocaleString()],
        ['图纸', `${(sheetBundle?.sheets.length ?? result.sheets?.length ?? 1)} 张 · ${displayLabel}`],
        ['图层', `${displayLayers.length}`],
        ['楼层', `${floors} 层 · 总高 ${((floors * height) / 1000).toFixed(1)} m`],
        ['块定义', `${result.blockCount}`],
        ['三维', mesh ? `${mesh.triangleCount.toLocaleString()} 面` : '—'],
      ]
    : []

  return (
    <div className="app">
      <header className="header">
        <div className="brand">
          <span className="brand-mark">CAD</span>
          <span className="brand-name">2D / 3D 转换器</span>
        </div>
        <div className="header-file" title={result?.fileName}>
          {result ? result.fileName : '未加载文件'}
        </div>
        <div className="tabs">
          {(['split', '2d', '3d'] as ViewMode[]).map((m) => (
            <button
              key={m}
              type="button"
              className={`tab ${mode === m ? 'active' : ''}`}
              onClick={() => setMode(m)}
            >
              {m === 'split' ? '分屏' : m === '2d' ? '二维' : '三维'}
            </button>
          ))}
        </div>
        <div className="header-actions">
          <button
            type="button"
            className="btn btn-primary"
            onClick={() => setSvg3dOpen(true)}
            title="上传 SVG 自动生成工控风格 3D（建筑/楼层/设备/管线）"
          >
            SVG → 3D
          </button>
          <button
            type="button"
            className={`btn ${wireframe ? 'active' : ''}`}
            onClick={() => setWireframe((v) => !v)}
          >
            线框
          </button>
          {result && (
            <>
              {(['obj', 'glb', 'svg', 'dxf'] as const)
                .filter((t) => (t === 'obj' || t === 'glb' ? Boolean(region) || buildAll : true))
                .map((t) => (
                <a
                  key={t}
                  className="btn"
                  href={exportUrl(
                    result.jobId,
                    t,
                    { height, thickness, baseElevation, floors, slabThickness, region },
                    activeSheet,
                  )}
                  download
                  title={
                    t === 'dxf'
                      ? '下载原始 DXF'
                      : `导出当前图纸：${displayLabel}${region && (t === 'obj' || t === 'glb') ? '（仅选区）' : ''}`
                  }
                >
                  {t.toUpperCase()}
                </a>
              ))}
            </>
          )}
        </div>
      </header>

      <div className="body">
        <aside className="sidebar">
          <UploadPanel busy={busy} progress={progress} onFile={handleUpload} onDemo={handleDemo} />

          {result && (
            <SheetPanel
              sheets={sheetBundle?.sheets ?? result.sheets ?? []}
              activeSheet={activeSheet}
              requestedMode={requestedMode}
              effectiveMode={effectiveMode}
              notice={sheetNotice}
              loading={sheetsLoading}
              unitName={result.unitName}
              totalEntities={totalEntities}
              onSelect={setActiveSheet}
              onMode={setRequestedMode}
            />
          )}

          <section className="panel">
            <h3 className="panel-title">拉伸参数</h3>
            <label className="field">
              <span>
                层高 <b>{height} mm</b>
              </span>
              <input
                type="range"
                min={600}
                max={12000}
                step={100}
                value={height}
                onChange={(e) => setHeight(Number(e.target.value))}
              />
            </label>
            <label className="field">
              <span>
                楼层数 <b>{floors} 层</b>
              </span>
              <input
                type="range"
                min={1}
                max={30}
                step={1}
                value={floors}
                onChange={(e) => setFloors(Number(e.target.value))}
              />
            </label>
            <label className="field">
              <span>
                楼板厚 <b>{slabThickness} mm</b>
              </span>
              <input
                type="range"
                min={0}
                max={400}
                step={20}
                value={slabThickness}
                onChange={(e) => setSlabThickness(Number(e.target.value))}
              />
            </label>
            <label className="field">
              <span>
                墙厚 <b>{thickness} mm</b>
              </span>
              <input
                type="range"
                min={40}
                max={600}
                step={10}
                value={thickness}
                onChange={(e) => setThickness(Number(e.target.value))}
              />
            </label>
            <label className="field">
              <span>
                底面标高 <b>{baseElevation} mm</b>
              </span>
              <input
                type="range"
                min={-3000}
                max={3000}
                step={50}
                value={baseElevation}
                onChange={(e) => setBaseElevation(Number(e.target.value))}
              />
            </label>
            <p className="hint">
              同一张平面按楼层数向上堆叠；WALL/墙 图层生成墙体，WINDOW/DOOR/门窗 图层作为真实洞口切割墙体；闭合墙线按墙环处理，楼板取自最外层墙环或 SLAB 图层。
            </p>
          </section>

          {result && (
            <section className="panel">
              <h3 className="panel-title">三维范围</h3>
              <div className={`region-summary ${region || buildAll ? 'active' : ''}`}>
                {region ? (
                  <>
                    <b>
                      {fmtLength((region[2] - region[0]) * result.unitToMm)} ×{' '}
                      {fmtLength((region[3] - region[1]) * result.unitToMm)}
                    </b>
                    <span>只拉伸选区内的图元</span>
                  </>
                ) : buildAll ? (
                  <>
                    <b>整张图纸</b>
                    <span>已按整图生成三维</span>
                  </>
                ) : (
                  <>
                    <b>尚未生成三维</b>
                    <span>先框选区域，或整图转换</span>
                  </>
                )}
              </div>
              <div className="row-actions">
                <button
                  type="button"
                  className={`btn ${selecting ? 'active' : ''}`}
                  onClick={() => {
                    setMode('2d')
                    setSelecting((v) => !v)
                  }}
                >
                  {selecting ? '取消框选' : '在二维图上框选'}
                </button>
                <button
                  type="button"
                  className={`btn ${buildAll && !region ? 'active' : ''}`}
                  onClick={() => {
                    setSelecting(false)
                    setRegion(null)
                    setBuildAll(true)
                  }}
                >
                  整图转 3D
                </button>
                {(region || buildAll) && (
                  <button
                    type="button"
                    className="btn"
                    onClick={() => {
                      setRegion(null)
                      setBuildAll(false)
                      setSelecting(false)
                    }}
                  >
                    清除
                  </button>
                )}
              </div>
              <p className="hint">
                {region
                  ? '三维建模与 OBJ/GLB 导出只处理选区；SVG 仍导出整张二维图。'
                  : '默认只对框选区域建模，避免大图纸全量转换。需要整张图纸时点「整图转 3D」，再框选会切换为选区建模。'}
              </p>
            </section>
          )}

          {result && (
            <LayerPanel
              layers={displayLayers}
              hidden={hidden}
              onToggle={toggleLayer}
              onIsolate={isolateLayer}
              onShowAll={() => setHidden(new Set())}
            />
          )}

          {result && (
            <section className="panel">
              <h3 className="panel-title">统计</h3>
              <dl className="stats">
                {stats.map(([k, v]) => (
                  <div className="stat-row" key={k}>
                    <dt>{k}</dt>
                    <dd title={v}>{v}</dd>
                  </div>
                ))}
                {mesh && mesh.bbox && (
                  <div className="stat-row">
                    <dt>包围盒</dt>
                    <dd>
                      {Math.round(mesh.bbox[3] - mesh.bbox[0])} × {Math.round(mesh.bbox[4] - mesh.bbox[1])} ×{' '}
                      {Math.round(mesh.bbox[5] - mesh.bbox[2])} mm
                    </dd>
                  </div>
                )}
              </dl>
              {mesh && mesh.stats.truncated === true && (
                <ul className="warnings">
                  <li>三维网格已达上限被截断，请关闭部分图层或调大 cad.max-triangles</li>
                </ul>
              )}
              {result.warnings.length > 0 && (
                <ul className="warnings">
                  {result.warnings.map((w, i) => (
                    <li key={`${i}-${w}`}>{w}</li>
                  ))}
                </ul>
              )}
            </section>
          )}
        </aside>

        <main className="content">
          {error && (
            <div className="error-banner">
              <span>{error}</span>
              <button type="button" onClick={() => setError(null)}>
                关闭
              </button>
            </div>
          )}

          {!result && (
            <div className="empty-state">
              <div className="empty-card">
                <div className="empty-icon">◫</div>
                <h2>上传 CAD 图纸开始转换</h2>
                <p>
                  支持 DXF（ASCII，R12 ~ R2018）与 DWG（需配置外部转换器）。
                  <br />
                  自动识别一个 DXF 里的多张图纸，可分别查看二维与三维。
                </p>
                <button type="button" className="btn btn-primary" onClick={handleDemo} disabled={busy}>
                  {busy ? '加载中…' : '加载示例图纸'}
                </button>
              </div>
            </div>
          )}

          {result && (
            <div className={`viewers mode-${mode}`}>
              {mode !== '3d' && (
                <div className="pane">
                  <div className="pane-title">
                    二维视图 · {displayLabel}
                    <span>{selecting ? '拖拽框选三维范围…' : `${previewCount.toLocaleString()} 个图元`}</span>
                  </div>
                  <Viewer2D
                    entities={displayEntities}
                    hiddenLayers={hidden}
                    bbox={displayBbox}
                    fitBBox={fitBBox}
                    resetKey={`${result.jobId}:${activeSheet ?? 'all'}:${requestedMode}`}
                    sheetFrames={sheetFrames}
                    region={region}
                    selecting={selecting}
                    unitToMm={result.unitToMm}
                    onRegionChange={(next) => {
                      setBuildAll(false)
                      setRegion(next)
                    }}
                    onSelectingChange={setSelecting}
                    onCursor={setCursor}
                  />
                </div>
              )}
              {mode !== '2d' && (
                <div className="pane">
                  <div className="pane-title">
                    三维模型 · {displayLabel}
                    {region ? ' · 选区' : buildAll ? ' · 整图' : ' · 待框选'}
                    <span>{mesh ? `${mesh.triangleCount.toLocaleString()} 三角面` : meshLoading ? '生成中…' : '未生成'}</span>
                  </div>
                  <Viewer3D
                    mesh={mesh}
                    loading={meshLoading}
                    wireframe={wireframe}
                    emptyText={
                      region
                        ? '选区内没有可拉伸的图元，请重新框选'
                        : '先在二维图上框选一块区域，或点左侧「整图转 3D」'
                    }
                  />
                </div>
              )}
            </div>
          )}
        </main>
      </div>

      <Svg3DModal open={svg3dOpen} onClose={() => setSvg3dOpen(false)} />

      <footer className="statusbar">        <span>
          光标 X {cursor ? cursor.x.toFixed(1) : '—'} · Y {cursor ? cursor.y.toFixed(1) : '—'}
          {result ? ` ${result.unitName}` : ''}
        </span>
        <span>
          {result
            ? `${displayLabel} · ${displayTotal.toLocaleString()} 图元 / ${displayLayers.length} 图层  ·  作业 ${result.jobId}`
            : '就绪'}
        </span>
      </footer>
    </div>
  )
}
