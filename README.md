# CAD 2D / 3D 转换器

上传 DXF（可选 DWG）→ 后端解析为归一化二维图元，并**自动识别其中包含的若干张图纸** → 前端 Canvas 总览 / 逐张查看；**默认先只转二维**，在二维图上框选一块区域后，后端只把该区域内的图元裁剪并拉伸为**建筑风格的多层三维体量**（白墙、楼板线脚、深色基座、门窗真实开洞）→ three.js 三维预览，可导出 **OBJ / GLB / 2D SVG / 3D SVG**。需要整张图纸时可在「三维范围」面板显式点「整图转 3D」；楼层数由参数控制。

另外内置 **SVG → 3D 工控场景**：点右上角 `SVG → 3D`，上传厂区总平面 SVG，自动识别建筑、楼层、设备、管线并生成工控风格三维场景。

- 后端：Java 17 + Spring Boot 3.5（Maven）
- 前端：React 18 + TypeScript + Vite + three.js
- DXF 解析：**NanoDXF 1.9.0**（纯 Java，自动编码检测、INSERT 递归展开、OCS/WCS、容错；JTS 几何）
- 3D：自研建筑体量拉伸（墙环 / 门窗洞口 / 楼板 / 多层堆叠），无闭源依赖

```
┌────────────┐   multipart    ┌───────────────────────────────────────────┐
│  React UI  │ ─────────────► │  DxfParser (NanoDXF + 适配层)              │
│  图纸列表  │ ◄───────────── │  SheetSplitter → SheetDef[] (图元下标)     │
│  2D Canvas │ ◄───────────── │  EntityDto[] (LINE/POLYLINE/TEXT/FACE3D) │
│  three.js  │ ◄───────────── │  ExtrusionService → MeshPayload          │
└────────────┘  mesh JSON     └───────────────────────────────────────────┘
                                      │
                              OBJ / GLB / SVG 导出（可按图纸）
```

## 快速开始

### 1. 后端（8080）

```bash
cd backend
mvn spring-boot:run
```

处理大图纸时建议显式给足堆内存（256MB DXF 解析 + 建模约需 1–2GB）：

```bash
mvn -DskipTests package
java -Xmx2g -jar target/cad2model-1.0.0.jar
```

未安装 Maven 时：`brew install maven`，或用 IntelliJ IDEA 直接打开 `backend/pom.xml` 运行 `Cad2ModelApplication`（VM options 加 `-Xmx2g`）。

### 2. 前端（5173）

```bash
cd frontend
npm install
npm run dev
```

打开 http://localhost:5173 ，点「加载示例图纸」即可看到内置的 9m×7m 两居室平面（含门块引用、圆弧、柱、文字）。也可以用 `http://localhost:5173/?demo=1` 直接进入示例。

`samples/` 是本地生成目录（默认已加入 `.gitignore`，大图纸/导出成品不随仓库提交），运行示例或导出后可在本地比对：

| 文件 | 说明 |
| --- | --- |
| `demo-apartment.dxf` | 示例源图纸（mm，含 LAYER 表与 DOOR_900 块） |
| `demo-apartment.obj` | 拉伸结果（单层 820 三角面，高 3000mm） |
| `demo-apartment.glb` | 带顶点色的 glTF 2.0，可拖进任意查看器 |
| `demo-apartment.svg` | 二维矢量图（白底，可打印） |
| `demo-building-6f.png` | 6 层建筑风格预览（楼板线脚 / 门窗格 / 深色基座） |
| `2f.dxf` | 128.7MB 真实 2F 图纸（12.2 万图元，含大量家具/设备/标注块） |
| `2f-preview.png` | NanoDXF 解析后的 2F 平面（默认只显示建筑图层） |
| `2f-3d-preview.png` | 2F 解析后「整图转 3D」效果（15,268 三角面） |
| `3d-vector-preview.png` | 由 3D 模型投影生成的纯矢量线稿（透明背景） |
| `3d-color-preview.png` | 由 3D 模型生成彩色纯矢量立体图（面填充 + 线稿叠加） |
| `svg3d-demo.png` | SVG 自动生成工控风格 3D 厂区场景 |
| `multi-sheet-demo.dxf` | **3 张图框横排**，用于体验自动拆分为 3 张图纸、标题栏命名、逐张查看 |
| `multi-layout-demo.dxf` | **2 个布局视口**，用于体验按布局拆分 |

> 前端通过 Vite proxy 把 `/api` 转发到 `http://localhost:8080`；生产环境可用 `VITE_API_BASE` 指定后端地址，或把 `npm run build` 产物交给 Nginx / Spring 静态资源托管。

## 一个 DXF 里的多张图纸（自动拆分）

工程图纸经常「一个 DXF 装十几张图」。上传后左侧「图纸」面板会直接显示**识别到的图纸数量**，总览视图用青色虚线框 + 编号标出每张图的范围；点某一张即只看那一张，二维视图自动缩放到该图纸，三维只拉伸该图纸，导出也只导出该图纸（文件名带 `-s0` 等后缀）。「全部图纸」可随时切回整图。

### DXF 里多张图的三种常见组织方式

| 组织方式 | 识别策略 | 说明 |
| --- | --- | --- |
| 多个**布局视口** | `layout` | 从 BLOCKS 段的 `*Paper_Space*` 块读取 VIEWPORT 的视图中心（组码 12/22）与视图高度（45），换算成模型空间可见矩形来裁剪图元 |
| 模型空间里**横排/矩阵排的多个图框** | `frame` | 国内设计院最常见。识别闭合矩形多段线，以及图框专用图层上 4 条 LINE 拼成的图框；从框内标题栏文字提取图名 |
| 没有图框、靠空白分开的多块图形 | `cluster` | 按图元在 X/Y 上投影直方图的「深谷」切分，适合横排或矩阵排布 |

另有 `layer`（每个图层一张，适合坐标重叠的叠图）与 `none`（不拆分）。`auto` 的优先级是 **布局视口 → 图框 → 整图**：与 CAD 快速看图等查看器一致，没有图框/视口时把模型空间当作一张图，**不自动按空白间隔拆分**；空白间隔分区保留为手动模式，避免把建筑分区、图例、家具块误判成多张图纸。

### 防误判

图框必须满足「近似矩形、尺寸足够、宽高比合理」，且同一套图纸的图框要**尺寸相近、彼此不重叠**；若存在「图框 / 图签 / TK / FRAME / TITLE」等专用图层上的候选框，只信任这些图层。这样示例户型里的外墙、家具闭合矩形不会被误当成图框（对应回归测试 `apartmentFloorPlanIsNotMistakenForMultipleSheets`）。空白间隔分区同样要求空白带宽度 ≥ 4%、两侧都有 ≥ 5% 的图元、每个区块内容足够，避免把房间内的空白切开。

### 不丢数据

图元按**中心点**归属到范围最小且包含它的图纸；落在所有图框外的图元会单独成为「框外图元 / 未归类」一张图，因此拆分前后图元总数一致。`SheetDef` 只保存图元下标数组，不为大图纸复制图元对象；`/sheets` 返回的每张图纸按图纸数分摊抽稀上限，2D 与 3D 不会因此变慢。

识别不准时直接在「拆分方式」下拉里换策略即可，无需重新上传文件。

### 接口

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/cad/{jobId}/sheets?mode=auto` | 按指定方式重新拆分，返回每张图纸的完整 2D 数据（含抽稀图元、图层、包围盒） |
| GET | `/api/cad/{jobId}/sheet/{sheetId}` | 只取一张图纸（不按图纸数分摊抽稀上限） |
| POST | `/api/cad/{jobId}/mesh` | body 增加 `sheetId`，只拉伸该图纸 |
| GET | `/api/cad/{jobId}/export/{obj\|glb\|svg}?sheetId=s0` | 按图纸导出（SVG 用该图纸完整图元，OBJ/GLB 用该图纸网格） |

`/convert` 与 `/demo` 的响应里也带轻量 `sheets`（id / 名称 / bbox / 图元数 / 来源）、`sheetMode`、`sheetNotice`，前端无需额外请求就能先显示图纸数量。

SVG 导出会按 `maxWidth` / `maxHeight` 等比缩放到屏幕内（默认 1920×1080；前端取 `min(screen.availWidth, innerWidth)`），`viewBox` 仍保留完整图纸坐标，矢量细节不损失，只是显示尺寸不再几万像素。

## 真实图纸兼容性（对齐 CAD 快速看图）

处理大图纸时，解析/视图行为尽量与 CAD 快速看图等查看器一致：

- **解析交给 NanoDXF**：组码读取、GBK/UTF-8 检测、块基点/缩放/旋转、嵌套 INSERT 展开、OCS/WCS 都由 NanoDXF 完成；适配层只做几何转换与业务过滤。
- **不自动按空白拆分**：`auto` 只有在读到 ≥2 个布局视口或 ≥2 个图框时才拆图；否则整张模型空间作为一张图纸显示。需要按空白分区时手动选择「空白间隔分区」。
- **忽略图纸空间图元**：NanoDXF 的 `PaperSpaceFilter` 会过滤 `67=1` 的布局图元；标题栏、视口线不混进模型空间。
- **图层可见性**：CAD 里冻结（70 bit）或关闭（62 为负）的图层默认隐藏；有明确建筑图层时，默认只显示墙/门窗/柱/楼梯/楼板，MEP、家具、标注需在「图层」面板点「全部显示」打开。
- **初始视图优先结构墙**：2D 初始 fit 优先使用 `A-WALL / S-WALL / WALL` 图层范围，避免少量远离主图的标注/家具块把建筑平面缩成一个点。
- **警告汇总**：缺失块引用、未展开 INSERT 等重复提示会合并，不再刷屏几百条。
- **大文件预览**：仍按 `cad.max-preview-entities` 等间隔抽样 2D 预览，完整图元保留在服务端用于 3D/导出。

## SVG 自动生成 3D 工控场景

点右上角 `SVG → 3D` 打开独立工作台，上传厂区/车间总平面 SVG（纯矢量），自动生成工控行业风格三维场景：

- **建筑**：面积较大的闭合轮廓自动拉伸为多层体块，带楼板线脚和角柱；
- **楼层**：优先从图形内文字识别 `3F` / `3层` 等楼层数，否则使用左侧「默认楼层」；
- **设备**：较小的闭合矩形/多边形/圆形拉伸为设备，橙/青/钢蓝工业配色，圆形按储罐/筒体处理；
- **管线**：开放折线/长线生成架空管廊和支腿；
- **风格**：深蓝背景、青蓝轮廓、橙色设备、钢结构色，沿用 3D 视图的阴影/地面；
- **交互**：楼层、层高、设备高度可实时调整；可继续用 3D 视图的 `彩绘` / `线稿` / `SVG` 导出。

识别规则是前端启发式：优先看 `data-role="building|equipment|pipe|site"`，再看 `id/class` 中的建筑/设备/管线关键字，最后按闭合面积和尺寸分类。SVG 几何解析使用 **three.js `SVGLoader`**（自动处理 `transform`、`viewBox`、曲线、`<use>`、填充/描边），文字用 DOMParser 单独提取；纯线稿 SVG（只有离散线段、没有闭合轮廓）不包含足够语义，无法可靠还原建筑/设备，会提示改用总平面图或带填充的矢量图。

入口代码：`frontend/src/components/Svg3DModal.tsx`、`frontend/src/lib/svg3d.ts`；示例图：`frontend/public/industrial-demo.svg`。

## 大文件与性能（上限 256MB）

| 配置 | 默认值 | 说明 |
| --- | --- | --- |
| `spring.servlet.multipart.max-file-size` | `256MB` | 单文件上传上限 |
| `spring.servlet.multipart.max-request-size` | `300MB` | 比单文件略大，容纳 multipart 边界开销，避免刚好 256MB 的文件被误拒 |
| `spring.servlet.multipart.file-size-threshold` | `16MB` | 超过阈值写磁盘临时文件，不占 JVM 堆 |
| `server.tomcat.max-swallow-size` | `256MB` | 超限被拒时吞掉剩余请求体，避免前端只看到「网络错误」 |
| `cad.max-upload-bytes` | `268435456` | **单位是字节**（= 256MB），服务端二次校验 |
| `cad.max-preview-entities` | `150000` | 超大图纸 2D 预览的等间隔抽样上限 |
| `cad.max-triangles` | `200000` | 单次三维网格三角面上限，防止响应过大 |

解析器改为 **NanoDXF + 适配层**（`dxf/DxfParser.java`）：NanoDXF 负责组码读取、GBK/UTF-8 检测、INSERT 递归展开、OCS/WCS 变换；适配层把 JTS 几何转换成 `EntityDto`，并处理图层可见性、单位、布局视口扫描与容错清理。128.7MB / 12.2 万图元的 `2F.dxf` 端到端 `/convert`（含上传）约 5.5s。

实测（本机，Java 25，`-Xmx2g`）：

| 文件 | 图元 | 端到端 `/convert` | 三维建模 |
| --- | --- | --- | --- |
| 示例图纸 2KB | 22 | 0.07s | 90ms / 单层 820 面、6 层 4920 面 |
| `2F.dxf` 128.7MB | 122,453（NanoDXF 展开后） | **5.51s**（含 128.7MB 上传） | 15,268 面（默认只建模建筑层） |
| 257MB 文件 | — | HTTP 413「文件超过 256MB 上传限制」 | — |

大图纸下布局视口扫描只在 ≤32MB 时执行，避免重复扫一遍 BLOCKS；超过 32MB 的图纸按整图显示，仍可用「图框识别」或手动选择拆分方式。

超大图纸的处理策略：

- **3D SVG 导出**（三维视图右上角）：
  - `彩绘`：从 3D 网格生成**彩色纯矢量立体图**（可见面按远到近填充 + 面法线明暗 + 线稿叠加，透明背景），是几何矢量而不是图片；示例 2F 约 1.2MB；
  - `线稿`：从 3D 网格投影生成**纯矢量 2D 线稿**（当前相机方向，轮廓/折角边 + 软件深度缓冲隐藏线消除，透明背景），示例约 722×1000、**约 10KB**，不是 DXF 原始线条；隐藏线是深度缓冲近似，极薄/共面结构可能有少量漏线；
  - `SVG`：当前视角的**透明渲染图** SVG（只保留模型，内嵌 PNG，示例约 380KB），适合需要保留材质/阴影的文档。
- **2D 预览**只返回 15 万抽样图元，`ParseResult.totalEntities` 是完整数量，界面「统计 / 警告」会提示；3D 建模与 SVG 导出仍使用服务端缓存的**完整**图元。
- **3D 网格**达到 20 万面即截断，`stats.truncated=true`，前端提示关闭部分图层或调大 `cad.max-triangles`。
- 前端上传改用 XHR 显示真实进度，2D Canvas 做视口裁剪 + 每 2000 图元分批 `stroke()`，几十万图元不会卡死浏览器。
- JSON 响应已开启 gzip（`server.compression`），40MB 网格 JSON 压缩后约几 MB。

## 上传 / 解析报错排查

| 报错 | 原因 | 处理 |
| --- | --- | --- |
| `未找到 ENTITIES 段`（也就是「找不到 entity 字段」） | 旧版按固定两行读取「组码行 + 值行」，文件里**多一个空行**就让后续所有配对奇偶错位，SECTION 识别失败 | 已修复：自动跳过空行 / 注释 / BOM 并重新同步，warnings 会提示「已自动跳过 N 行…」；若仍报错，响应里会给出文件头和识别到的段名 |
| `这是 DWG 二进制文件` | 把 `.dwg` 改名成 `.dxf`，或本就是 DWG | 在 CAD 中 `SAVEAS` 另存为 **ASCII DXF**，或配置 `cad.dwg.command` |
| `这是二进制 DXF` | AutoCAD 的 Binary DXF | 另存时选 ASCII DXF（R12 / R2000 / R2018） |
| `上传的是 压缩包 / PDF` | 直接传了 rar / zip / pdf | 解压后传 DXF |
| `文件超过 256MB 上传限制`（413） | 超过配置上限 | 清理外部参照、按图层拆分，或调大配置并同步加大堆内存 |
| `仅支持 .dxf / .dwg`（415） | 后缀不对 | 改成 `.dxf` |

## API

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/api/cad/convert` | 上传 `file`（.dxf / .dwg），返回解析结果 |
| POST | `/api/cad/demo` | 载入内置示例图纸 |
| GET | `/api/cad/{jobId}` | 取回解析结果 |
| GET | `/api/cad/{jobId}/sheets?mode=auto` | 图纸拆分列表（含每张的 2D 图元） |
| GET | `/api/cad/{jobId}/sheet/{sheetId}` | 单张图纸的 2D 数据 |
| POST | `/api/cad/{jobId}/mesh` | 生成三维网格（JSON），body 见下；可带 `sheetId` / `region` 只拉伸某张图纸或某个框选区域 |
| GET | `/api/cad/{jobId}/export/obj` | 导出 OBJ（可带 `height` / `thickness` / `floors` / `slabThickness` / `sheetId` / `region`） |
| GET | `/api/cad/{jobId}/export/glb` | 导出二进制 glTF 2.0（可带 `floors` / `slabThickness` / `sheetId` / `region`） |
| GET | `/api/cad/{jobId}/export/svg` | 导出二维矢量图（白底，可带 `sheetId` / `maxWidth` / `maxHeight`；默认不超过 1920×1080，前端按当前屏幕尺寸传参） |
| GET | `/api/cad/{jobId}/export/dxf` | 下载原始 DXF |

拉伸参数（单位统一为 mm）：

```json
{
  "height": 3000,
  "thickness": 240,
  "baseElevation": 0,
  "floors": 6,
  "slabThickness": 200,
  "curveSegments": 48,
  "layers": ["WALL", "COLUMN", "WINDOW", "DOOR"],
  "sheetId": "s0",
  "region": [0, 0, 4500, 7000]
}
```

`layers` 为 `null` 时使用全部图层；`sheetId` 为 `null` / `"all"` 时建模整图，指定后只拉伸该张拆分图纸（图纸 id 由 `/sheets` 返回）。`region` 为 `[minX, minY, maxX, maxY]`（**图纸单位**，即 2D 图元坐标系，不是毫米参数），图元会先裁剪到该矩形再建模；`null` / 省略表示整图。`floors` 为楼层数（同一平面堆叠），`slabThickness` 为楼板厚度（0 表示无楼板）。前端图层开关、图纸切换、楼层/楼板参数与框选区域都会直接驱动三维重建。

### 框选区域建模

上传后默认只解析二维，三维面板显示「尚未生成三维」。点二维视图右上角的 **▭**（或左侧「三维范围」里的「在二维图上框选」），在图上拖拽拉出矩形，松开后只拉伸该区域；点 **✕** / 「清除」可回到未生成状态。选区会叠加显示尺寸，左侧「三维范围」面板也会显示范围大小。确实需要整张图纸时，点「整图转 3D」显式全量转换（大图纸会明显更慢、网格更大）。

区域裁剪规则：直线/开放多段线（墙中心线）按矩形裁剪，跨越选区再进入会拆成多段；闭合多段线按矩形做 Sutherland–Hodgman 裁剪，仍保持闭合，可正常拉伸成体块；圆/圆弧只要与选区相交就整体保留（柱子可能略微伸出选区）。OBJ / GLB 导出会带上当前 `region`，SVG 仍按整张二维图导出。超大图纸上框选局部可以显著减少三角面数和响应体积。

## 三维建模规则（建筑风格）

| 二维图元 | 三维处理 |
| --- | --- |
| WALL / 墙 图层的闭合多段线 | 按**墙环**逐边生成墙体，不再拉成实心体块；最外层墙环作为楼板轮廓 |
| WALL / 墙 图层的 LINE / 开放 POLYLINE / ARC | 视为墙中心线，按 `thickness` 向两侧斜接偏移，生成有厚度的墙体（含顶底面与端头封口） |
| WINDOW / DOOR / 门窗 图层 | **不直接建模**，而是作为洞口切割墙体：窗生成窗台/过梁/深色玻璃/深灰窗框，门生成过梁/门板 |
| 其他闭合多段线、CIRCLE | 沿轮廓拉伸为棱柱（家具、柱；COLUMN/柱 图层用深色） |
| 3DFACE / SOLID | 直接作为三角面进入网格 |
| TEXT / POINT | 跳过（缺字体与锚点语义），计入 `stats.skipped` |

### 多层与楼板

- `floors`（默认 1）：同一张平面按 `height`（层高）向上堆叠，每层重复墙体、门窗与楼板；`stats.totalHeightMm = floors × height`。
- 楼板：优先取 `SLAB / 楼板` 图层的闭合轮廓，否则取**最外层墙环**；每层一块，厚度 `slabThickness`（默认 200mm，0 表示不生成）。楼板会略微挑出墙面，形成参考图里每层的水平线脚。
- 配色：外墙上部暖白/浅灰、首层外立面深红基座、内墙暖白、楼板浅灰（侧边深一号形成线脚）、玻璃深蓝、窗框深灰、门板深木色、柱深色。
- 门窗尺寸：窗台 900mm、窗顶 2400mm；门高 2100mm；窗框 60mm。层高过低时会按比例收缩。
- **渲染**：顶点色 + `MeshStandardMaterial`；Hemisphere + 主方向光 + 冷色补光，主光投 **PCF 软阴影**，地面用 `ShadowMaterial` 承接阴影（不会额外铺一块亮色地面），ACES 色调映射。3D 视图左上角有构件配色图例（内墙/外墙/楼板/玻璃/窗框/门/柱）。

实现细节：
- **结构层过滤**：图纸里存在 WALL/墙 图层时，3D 只拉伸墙体、楼板、柱等结构层；家具、MEP、标注层只参与 2D，避免三维被几十万个家具块淹没。没有墙图层时才退回“所有闭合多段线都当体块”的兼容模式。
- **门窗识别**：只认 `WINDOW / DOOR / 门窗 / 窗 / 门 / GLAZ / CURTAIN` 等图层名；窗用双线或块、门用门扇+开启弧线均可，按包围盒在墙面上的投影打断墙体。隐藏对应图层后，洞口也随之取消。
- **三角化**：耳切法（`Triangulator`），可处理凹多边形；楼板目前按外轮廓整块生成，**内院/天井暂不挖空**。
- **斜接偏移**：`1/cos(θ/2)` 计算斜接向量，锐角处限幅 5 倍，避免尖角过长。
- **单位**：解析 `$INSUNITS` 得到 `unitToMm`，图纸单位与毫米自动换算（前端参数始终按毫米输入）。
- **坐标轴**：DXF 为 Z-up，three.js 为 Y-up，转换时映射 `(x, y, z) → (x, z, -y)`。
- **网格格式**：顶点独立展开（非共享），平面法线 + 顶点色，前端可直接 `BufferAttribute` 构建，无需加载器。

## 目录结构

```
cad2model/
├── backend/
│   └── src/main/java/com/example/cad2model/
│       ├── dxf/DxfParser.java          # NanoDXF 适配层（实体/图层/单位/布局扫描）
│       ├── service/ExtrusionService.java  # 2D → 3D 拉伸
│       ├── service/RegionFilter.java      # 框选区域裁剪（线段 / 多边形）
│       ├── service/Triangulator.java   # 耳切三角化
│       ├── service/MeshBuilder.java     # 三角缓冲构建
│       ├── service/SheetSplitter.java   # 多张图纸识别（布局/图框/间隔/图层）
│       ├── service/SheetDef.java       # 图纸定义（只存图元下标）
│       ├── service/CadService.java      # 解析作业缓存 + 图纸缓存（内存 + TTL）
│       ├── service/DwgConverter.java    # DWG 外部转换器适配
│       ├── model/{SheetMeta,SheetDto,SheetListDto,LayoutInfo}.java
│       ├── export/{Obj,Glb,Svg}Exporter.java
│       ├── web/CadController.java       # REST 接口
│       └── demo/DemoDxfFactory.java     # 内置示例图纸生成
└── frontend/src/
    ├── lib/vector3d.ts          # 3D 网格 → 纯矢量线稿（深度缓冲隐藏线）
    ├── lib/svg3d.ts             # SVGLoader → 工控风格 3D 场景
    ├── App.tsx                  # 布局 / 状态 / 参数与图纸联动
    ├── components/SheetPanel.tsx # 图纸列表 + 拆分方式切换
    ├── components/Svg3DModal.tsx # SVG → 3D 工控场景工作台
    ├── components/Viewer2D.tsx  # Canvas 2D：平移缩放、图层过滤、框选
    ├── components/Viewer3D.tsx  # three.js：网格构建、光照、OrbitControls
    ├── components/{UploadPanel,LayerPanel}.tsx
    └── lib/{api,types}.ts
```

`frontend/public/industrial-demo.svg` 是 SVG → 3D 的示例厂区总平面。

## DWG 支持

DWG 是 Autodesk 私有二进制格式，Java 侧无合规开源实现，工程上统一用外部转换器。配置后即可直接上传 DWG：

```yaml
cad:
  dwg:
    enabled: true
    command: "ODAFileConverter {in} {out} ACAD2018 DXF 0 1"
```

`{in}` / `{out}` 由服务端替换为临时文件路径。也可用 LibreDWG 的 `dwg2dxf {in} -o {out}`。未配置时上传 DWG 会返回 415 并提示「先另存为 DXF」。

## 已知限制

1. 几何图元只取模型空间；图纸空间布局仅用于读取视口范围做图纸拆分，布局里的标题栏/标注不作为 2D 图元渲染。NanoDXF 会过滤图纸空间实体；无 SECTION 包裹的裸 DXF 会包装成模型空间解析。图框识别依赖闭合矩形或图框专用图层。
2. NanoDXF 能解析 SPLINE / HATCH / LEADER，但本工程的 2D/3D 适配层目前跳过 HATCH / DIMENSION / LEADER / MULTILEADER / IMAGE / WIPEOUT；SPLINE 会按离散折线参与 2D/墙体建模。
3. 块引用由 NanoDXF 递归展开；不渲染块内 ATTDEF/ATTRIB 文本，动态块只按当前可见几何展开。
4. 门窗开洞基于 **图层名 + 包围盒投影**，不是通用二维布尔运算：曲线墙/斜墙上的门窗可能识别不到；门窗图层被隐藏时墙体不开洞。门窗尺寸按固定规则（窗台 900 / 窗顶 2400 / 门高 2100mm）。
5. 楼板按最外层墙环整块生成，**内院/天井暂不挖空**；`Triangulator` 仍不支持带洞多边形，自交轮廓会退化为扇形填充。
6. 默认只显示建筑图层（WALL/墙/DOOR/门/WINDOW/窗/COLUMN/柱/STAIR/楼梯/SLAB/楼板/RAIL，以及名为 TEXT 的图层），MEP、家具、标注等图层在「图层」面板点「全部显示」可打开；3D 始终只拉伸结构层。
7. 解析结果存放在单机内存（默认 TTL 30 分钟），多实例部署需换成 Redis / 对象存储。

## 扩展方向

- **精确开洞**：引入 2D 布尔运算（JTS `OverlayNG`）从墙面多边形中减去洞口，支持曲线墙、异形门窗与内院楼板挖空。
- **按图纸楼层信息建模**：当前用「楼层数」参数堆叠同一平面；后续可从图层名（1F/2F）或标高自动识别真实楼层。
- **材质分组**：`MeshBuilder` 已按面类型着色，可扩展为按图层输出多 primitive / 多 group，导出带材质的 GLB。
- **大图纸优化**：已做视口裁剪与分批绘制，进一步可加空间索引（四叉树 / R-tree）或服务端瓦片化。
- **异步任务**：大文件解析改为队列 + WebSocket 进度推送。
- **图纸手动校正**：在 2D 上框选 / 合并 / 重命名图纸，或按图框 INSERT 的块名分组，弥补自动识别不准的边缘情况。

## 验证

```bash
cd backend && mvn test
```

`CadPipelineTest` 覆盖：示例图纸解析（含块展开/圆弧/图层色/单位）、块基点换算、拉伸结果（三角面数、包围盒高度 = 3000mm）、图层过滤、框选区域裁剪与校验、多层堆叠/楼板、门窗洞口尺寸与玻璃/门板生成、OBJ/GLB/SVG 导出（GLB 头部与总长度校验）。共 12 项。

`DxfRobustnessTest` 覆盖：多余空行（旧版报「未找到 ENTITIES 段」的元凶）、BOM + 999 注释 + CRLF、CR-only 换行、组码行前后空格、裸 DXF、GBK 中文图层名、DWG/二进制 DXF/压缩包魔数诊断、30k 图元大文件流式解析、256MB 配置 / 预览抽稀 / 三角面上限。共 9 项。

`SheetSplitterTest` 覆盖：3 个多段线图框的自动拆分与标题栏命名、4 条 LINE 拼成的图框、2 个布局视口按模型空间范围拆分、auto 不按空白间隔拆图、手动空白间隔分区、按图层分组、不拆分、单张户型图不被误拆的回归。共 9 项。

全部 **30 项**单测通过；前端 `npm run build`（`tsc --noEmit` 严格模式）通过。
