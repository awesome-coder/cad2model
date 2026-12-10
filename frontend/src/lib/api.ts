import type { ExportType, MeshParams, MeshPayload, ParseResult, SheetDto, SheetListDto, SheetMode } from './types'

const BASE = (import.meta.env.VITE_API_BASE as string | undefined) ?? ''

async function readError(res: Response): Promise<string> {
  try {
    const body = await res.json()
    if (body && typeof body.message === 'string') return body.message
  } catch {
    // 非 JSON 响应
  }
  return `请求失败（HTTP ${res.status}）`
}

async function json<T>(res: Response): Promise<T> {
  if (!res.ok) throw new Error(await readError(res))
  return (await res.json()) as T
}

/** 用 XHR 上传 256MB 级文件时能看到真实进度；fetch 的 FormData 没有上传进度事件。 */
export async function uploadCad(file: File, onProgress?: (percent: number) => void): Promise<ParseResult> {
  return new Promise((resolve, reject) => {
    const xhr = new XMLHttpRequest()
    xhr.open('POST', `${BASE}/api/cad/convert`)
    xhr.upload.onprogress = (e) => {
      if (e.lengthComputable && onProgress) {
        onProgress(Math.min(100, Math.round((e.loaded / e.total) * 100)))
      }
    }
    xhr.onload = () => {
      let body: unknown = null
      try {
        body = JSON.parse(xhr.responseText)
      } catch {
        // 非 JSON 响应（例如网关返回的 HTML 错误页）
      }
      const obj = body as { message?: string; entities?: unknown } | null
      if (xhr.status >= 200 && xhr.status < 300) {
        if (!obj || !Array.isArray(obj.entities)) {
          reject(new Error('服务端响应缺少 entities 字段：可能返回了错误页，或 Vite 代理未指向后端'))
          return
        }
        resolve(body as ParseResult)
      } else {
        reject(new Error(obj?.message ?? `请求失败（HTTP ${xhr.status}）`))
      }
    }
    xhr.onerror = () => reject(new Error('上传中断：请确认后端已启动、文件未超过 256MB 且网络正常'))
    xhr.onabort = () => reject(new Error('上传已取消'))
    const form = new FormData()
    form.append('file', file)
    xhr.send(form)
  })
}

export async function loadDemo(): Promise<ParseResult> {
  return json<ParseResult>(await fetch(`${BASE}/api/cad/demo`, { method: 'POST' }))
}

/** 按指定方式重新拆分，并一次性取回每张图纸的 2D 图元。 */
export async function fetchSheets(jobId: string, mode: SheetMode = 'auto'): Promise<SheetListDto> {
  return json<SheetListDto>(
    await fetch(`${BASE}/api/cad/${jobId}/sheets?mode=${encodeURIComponent(mode)}`),
  )
}

export async function fetchSheet(jobId: string, sheetId: string): Promise<SheetDto> {
  return json<SheetDto>(await fetch(`${BASE}/api/cad/${jobId}/sheet/${encodeURIComponent(sheetId)}`))
}

export async function fetchMesh(jobId: string, params: MeshParams): Promise<MeshPayload> {
  const res = await fetch(`${BASE}/api/cad/${jobId}/mesh`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(params),
  })
  return json<MeshPayload>(res)
}

export function exportUrl(
  jobId: string,
  type: ExportType,
  params?: MeshParams,
  sheetId?: string | null,
): string {
  const query = new URLSearchParams()
  if (params && (type === 'obj' || type === 'glb')) {
    query.set('height', String(params.height))
    query.set('thickness', String(params.thickness))
    query.set('floors', String(params.floors ?? 1))
    query.set('slabThickness', String(params.slabThickness ?? 200))
    // 框选区域只影响三维导出；SVG 仍导出整张二维图
    if (params.region) query.set('region', params.region.join(','))
  }
  if (type === 'svg') {
    // 导出尺寸不超过当前屏幕，viewBox 仍保留完整图纸坐标
    const screenW = typeof window !== 'undefined' ? window.screen?.availWidth || window.innerWidth : 1920
    const screenH = typeof window !== 'undefined' ? window.screen?.availHeight || window.innerHeight : 1080
    const viewW = typeof window !== 'undefined' ? window.innerWidth || screenW : screenW
    const viewH = typeof window !== 'undefined' ? window.innerHeight || screenH : screenH
    query.set('maxWidth', String(Math.max(1, Math.round(Math.min(screenW, viewW)))))
    query.set('maxHeight', String(Math.max(1, Math.round(Math.min(screenH, viewH)))))
  }
  if (sheetId && sheetId !== 'all' && type !== 'dxf') {
    query.set('sheetId', sheetId)
  }
  const qs = query.toString()
  return `${BASE}/api/cad/${jobId}/export/${type}${qs ? `?${qs}` : ''}`
}

export function sourceFileName(name: string): string {
  return name.replace(/\.[^.]+$/, '')
}
