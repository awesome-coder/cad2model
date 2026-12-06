import type { LayerInfo } from '../lib/types'

interface Props {
  layers: LayerInfo[]
  hidden: Set<string>
  onToggle: (name: string) => void
  onIsolate: (name: string) => void
  onShowAll: () => void
}

export default function LayerPanel({ layers, hidden, onToggle, onIsolate, onShowAll }: Props) {
  return (
    <section className="panel">
      <h3 className="panel-title">
        图层
        <button type="button" className="link" onClick={onShowAll}>
          全部显示
        </button>
      </h3>
      <p className="hint">默认只显示建筑图层（墙/门窗/柱/楼梯/楼板），点击「全部显示」可打开 MEP、家具、标注层。</p>
      <ul className="layers">
        {layers.map((layer) => {
          const visible = !hidden.has(layer.name)
          return (
            <li key={layer.name} className={visible ? '' : 'off'}>
              <button
                type="button"
                className="eye"
                title={visible ? '隐藏图层' : '显示图层'}
                onClick={() => onToggle(layer.name)}
              >
                {visible ? '◉' : '○'}
              </button>
              <span className="swatch" style={{ background: layer.color }} />
              <span className="layer-name" title={layer.name}>
                {layer.name}
              </span>
              <span className="layer-count">{layer.entityCount}</span>
              <button type="button" className="link" onClick={() => onIsolate(layer.name)}>
                隔离
              </button>
            </li>
          )
        })}
      </ul>
    </section>
  )
}
