import { useRef, useState } from 'react'

interface Props {
  busy: boolean
  /** 上传进度 0-100；null 表示当前没有上传任务 */
  progress: number | null
  onFile: (file: File) => void
  onDemo: () => void
}

const ACCEPT = '.dxf,.dwg'
const MAX_BYTES = 256 * 1024 * 1024

function formatSize(bytes: number): string {
  if (bytes >= 1024 * 1024) return `${(bytes / 1024 / 1024).toFixed(1)} MB`
  if (bytes >= 1024) return `${(bytes / 1024).toFixed(0)} KB`
  return `${bytes} B`
}

export default function UploadPanel({ busy, progress, onFile, onDemo }: Props) {
  const inputRef = useRef<HTMLInputElement>(null)
  const [over, setOver] = useState(false)
  const [fileMeta, setFileMeta] = useState('')
  const [sizeError, setSizeError] = useState<string | null>(null)

  const pick = (files: FileList | null) => {
    const file = files?.[0]
    if (!file) return
    if (file.size > MAX_BYTES) {
      setSizeError(`文件 ${formatSize(file.size)} 超过 256MB 上限，请在 CAD 中清理外部参照后再导出 DXF`)
      return
    }
    setSizeError(null)
    setFileMeta(`${file.name} · ${formatSize(file.size)}`)
    onFile(file)
  }

  const status = busy
    ? progress === null
      ? '服务端解析中…'
      : progress < 100
        ? `上传中 ${progress}%`
        : '上传完成，服务端解析中…'
    : '拖拽 DXF / DWG 到此'

  return (
    <section className="panel">
      <h3 className="panel-title">图纸文件</h3>
      <div
        className={`dropzone ${over ? 'over' : ''}`}
        onClick={() => inputRef.current?.click()}
        onDragOver={(e) => {
          e.preventDefault()
          setOver(true)
        }}
        onDragLeave={() => setOver(false)}
        onDrop={(e) => {
          e.preventDefault()
          setOver(false)
          pick(e.dataTransfer.files)
        }}
      >
        <strong>{status}</strong>
        <span>单文件上限 256MB · ASCII DXF 最快</span>
      </div>
      {busy && (
        <div className="progress-track" role="progressbar" aria-valuenow={progress ?? 0}>
          <div className="progress-bar" style={{ width: `${progress ?? 0}%` }} />
        </div>
      )}
      {fileMeta && !busy && <div className="file-meta">{fileMeta}</div>}
      {sizeError && <div className="size-error">{sizeError}</div>}
      <input
        ref={inputRef}
        type="file"
        accept={ACCEPT}
        hidden
        onChange={(e) => {
          pick(e.target.files)
          e.target.value = ''
        }}
      />
      <div className="row-actions">
        <button type="button" className="btn" onClick={() => inputRef.current?.click()} disabled={busy}>
          选择文件
        </button>
        <button type="button" className="btn" onClick={onDemo} disabled={busy}>
          示例图纸
        </button>
      </div>
    </section>
  )
}
