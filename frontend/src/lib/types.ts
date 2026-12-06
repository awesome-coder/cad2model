export type EntityType = 'LINE' | 'POLYLINE' | 'CIRCLE' | 'ARC' | 'TEXT' | 'POINT' | 'FACE3D'

export interface CadEntity {
  type: EntityType
  layer: string
  color: string
  points: number[][]
  closed?: boolean
  radius?: number
  startAngle?: number
  endAngle?: number
  text?: string
  textHeight?: number
  rotation?: number
}

export interface LayerInfo {
  name: string
  color: string
  entityCount: number
  frozen: boolean
}

/** 图纸拆分方式 */
export type SheetMode = 'auto' | 'layout' | 'frame' | 'cluster' | 'layer' | 'none'

/** 随 /convert 返回的轻量图纸清单 */
export interface SheetMeta {
  id: string
  name: string
  bbox: number[] | null
  entityCount: number
  source: string
  label: string
}

/** /{jobId}/sheets 返回的单张图纸，自带抽稀后的 2D 图元 */
export interface SheetDto extends SheetMeta {
  previewCount: number
  layers: LayerInfo[]
  entities: CadEntity[]
  counts: Record<string, number>
}

export interface SheetListDto {
  jobId: string
  mode: string
  notice: string
  sheets: SheetDto[]
}

export interface ParseResult {
  jobId: string
  fileName: string
  format: string
  unitName: string
  unitToMm: number
  layers: LayerInfo[]
  entities: CadEntity[]
  bbox: number[] | null
  counts: Record<string, number>
  warnings: string[]
  blockCount: number
  sizeBytes: number
  /** 服务端解析到的完整图元数；超大图纸时 entities 只是抽样预览 */
  totalEntities?: number
  /** 识别到的图纸清单（不含图元） */
  sheets?: SheetMeta[]
  sheetMode?: string
  sheetNotice?: string
}

export interface MeshPayload {
  positions: number[]
  normals: number[]
  colors: number[]
  indices: number[]
  vertexCount: number
  triangleCount: number
  bbox: number[] | null
  stats: Record<string, string | number | boolean>
}

/** [minX, minY, maxX, maxY]，与 2D 视图/图元坐标一致（图纸单位） */
export type Region = [number, number, number, number]

export interface MeshParams {
  height: number
  thickness: number
  baseElevation: number
  /** 楼层数：同一张平面按层高向上堆叠 */
  floors?: number
  /** 楼板厚度（mm），0 表示不生成楼板 */
  slabThickness?: number
  layers?: string[]
  /** 只拉伸某一张拆分图纸；空表示整图 */
  sheetId?: string | null
  /** 只拉伸该矩形区域内的图元；null 表示整图 */
  region?: Region | null
}

export type ExportType = 'obj' | 'glb' | 'svg' | 'dxf'
