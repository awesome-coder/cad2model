package com.example.cad2model.service;

import com.example.cad2model.model.EntityDto;
import com.example.cad2model.model.LayoutInfo;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 把一份 DXF 里「摞在一起的多张图纸」拆开。
 *
 * <p>工程图纸里「一个 DXF 多张图」通常有三种组织方式，对应三种识别策略：</p>
 * <ol>
 *   <li><b>布局视口</b>（{@code layout}）：BLOCKS 段里的 {@code *Paper_Space*} 布局各带若干
 *       VIEWPORT，视口在模型空间的可见矩形就是一张图的范围；</li>
 *   <li><b>模型空间图框</b>（{@code frame}）：国内设计院最常见，多张图横排/矩阵排在模型空间里，
 *       每张由闭合矩形图框（常来自图框块 INSERT 展开）圈定；</li>
 *   <li><b>空白间隔分区</b>（{@code cluster}）：没有图框时，按图元投影直方图的「深谷」把
 *       横排/矩阵排布的多张图切开。</li>
 * </ol>
 * 另有 {@code layer}（按图层分组，适合叠图）与 {@code none}（不拆分）。
 * {@code auto} 只采用「布局视口 → 图框」，两者都没有时按整图显示；不自动做空白间隔分区，
 * 避免把一张建筑平面里的分区、图例、家具块误判成多张图纸（与 CAD 快速看图等查看器行为一致）。
 *
 * <p>所有策略都只产出「图元下标数组」，不复制图元对象；大图纸因此几乎不增加内存。
 * 归属按图元中心点，跨框长图元归到中心点所在的那张图，框外图元单独成一张，保证不丢数据。</p>
 */
public final class SheetSplitter {

    public static final String MODE_AUTO = "auto";
    public static final String MODE_LAYOUT = "layout";
    public static final String MODE_FRAME = "frame";
    public static final String MODE_CLUSTER = "cluster";
    public static final String MODE_LAYER = "layer";
    public static final String MODE_NONE = "none";

    private static final Set<String> MODES = Set.of(
            MODE_AUTO, MODE_LAYOUT, MODE_FRAME, MODE_CLUSTER, MODE_LAYER, MODE_NONE);

    private static final int MAX_SHEETS = 200;
    private static final int GRID = 64;

    private static final String[] TITLE_HINTS = {
            "平面图", "系统图", "布置图", "详图", "大样", "立面", "剖面", "说明", "目录", "图例",
            "弱电", "电气", "照明", "消防", "安防", "综合布线", "监控", "广播", "机房", "桥架",
            "平面", "系统", "设计", "施工", "总图", "一层", "二层", "地下", "屋顶", "标准层",
            "PLAN", "ELEVATION", "SECTION", "DETAIL", "SCHEMATIC", "LAYOUT", "FLOOR", "LEGEND",
            "NOTES", "SITE", "POWER", "LIGHTING", "FIRE", "CCTV"
    };

    private static final String[] FRAME_LAYER_HINTS = {
            "图框", "图签", "标题栏", "边框", "TK", "FRAME", "BORDER", "TITLE", "SHEET", "BLOCK_TITLE"
    };

    private SheetSplitter() {
    }

    public record SplitResult(List<SheetDef> sheets, String mode, String notice) {
    }

    /** 一个候选图纸范围。name 非空时直接用作图纸名，否则由 assemble() 从图内文字推断。 */
    private record Rect(double[] box, String name, String source, String label, double score) {
        Rect(double[] box, String name, String source, String label) {
            this(box, name, source, label, 0);
        }
    }

    private record Geom(double[] boxes, double[] all, int n) {
    }

    // ------------------------------------------------------------------ 入口

    public static String normalize(String mode) {
        if (mode == null || mode.isBlank()) {
            return MODE_AUTO;
        }
        String m = mode.toLowerCase(Locale.ROOT).trim();
        return MODES.contains(m) ? m : MODE_AUTO;
    }

    public static SplitResult split(List<EntityDto> entities, List<LayoutInfo> layouts, String requestedMode) {
        String mode = normalize(requestedMode);
        List<EntityDto> es = entities == null ? List.of() : entities;
        List<LayoutInfo> ls = layouts == null ? List.of() : layouts;
        Geom g = geometry(es);
        if (g.n() == 0 || g.all() == null) {
            return single(es, MODE_NONE, "图纸为空，无法拆分");
        }

        if (MODE_NONE.equals(mode)) {
            return single(es, MODE_NONE, "未拆分：按整张图纸显示");
        }
        if (MODE_LAYER.equals(mode)) {
            return layerSheets(es, g);
        }

        // auto：布局视口 > 图框 > 整图。与 CAD 快速看图等查看器一致，默认把模型空间当作一张图；
        // 空白间隔分区容易把建筑分区、图例、家具块误判成多张图，保留为手动模式。
        if (MODE_LAYOUT.equals(mode)) {
            List<Rect> r = layoutRects(ls, g);
            if (r.size() < 2) {
                return single(es, MODE_NONE,
                        "未从 DXF 中读到 2 个以上带视口的布局（可能是 R12 图纸或布局里没有视口），已按整图显示；可试试「图框识别」");
            }
            return assemble(es, g, r, MODE_LAYOUT,
                    String.format(Locale.ROOT, "识别到 %d 个布局视口，每个视口作为一张图纸", r.size()));
        }
        if (MODE_FRAME.equals(mode)) {
            List<Rect> r = findFrames(es, g);
            if (r.isEmpty()) {
                return single(es, MODE_NONE,
                        "未检测到矩形图框，已按整图显示；可试试「空白间隔分区」或「按图层分组」");
            }
            return assemble(es, g, r, MODE_FRAME,
                    String.format(Locale.ROOT, "检测到 %d 个矩形图框，按图框拆分", r.size()));
        }
        if (MODE_CLUSTER.equals(mode)) {
            List<Rect> r = clusterRects(g);
            if (r.size() < 2) {
                return single(es, MODE_NONE, "未找到明显的图纸间隔，已按整图显示；可试试「按图层分组」");
            }
            return assemble(es, g, r, MODE_CLUSTER,
                    String.format(Locale.ROOT, "按空白间隔切出 %d 个图纸区域", r.size()));
        }

        List<Rect> layoutRects = layoutRects(ls, g);
        if (layoutRects.size() >= 2) {
            return assemble(es, g, layoutRects, MODE_LAYOUT,
                    String.format(Locale.ROOT, "自动识别：%d 个布局视口 → %d 张图纸", layoutRects.size(), layoutRects.size()));
        }
        List<Rect> frames = findFrames(es, g);
        if (frames.size() >= 2) {
            return assemble(es, g, frames, MODE_FRAME,
                    String.format(Locale.ROOT, "自动识别：%d 个矩形图框 → 拆分为 %d 张图纸", frames.size(), frames.size()));
        }
        return single(es, MODE_NONE,
                "未检测到布局视口或图框，已按整图显示（与 CAD 快速看图一致）。若图纸确实并排多张，可在拆分方式里手动选择「空白间隔分区」或「按图层分组」");
    }

    // ------------------------------------------------------------------ 组装

    private static SplitResult single(List<EntityDto> es, String mode, String notice) {
        int[] indices = new int[es.size()];
        for (int i = 0; i < indices.length; i++) {
            indices[i] = i;
        }
        SheetDef sheet = new SheetDef("all", "全部图元", null, "none", "整图", indices);
        return new SplitResult(List.of(sheet), mode, notice);
    }

    private static SplitResult assemble(List<EntityDto> es, Geom g, List<Rect> input,
                                        String mode, String notice) {
        List<Rect> rects = sortByReadingOrder(input);
        int n = g.n();
        int m = rects.size();
        @SuppressWarnings("unchecked")
        List<Integer>[] buckets = new List[m];
        for (int i = 0; i < m; i++) {
            buckets[i] = new ArrayList<>();
        }
        List<Integer> overflow = new ArrayList<>();

        // 空间网格加速归属：每个图元只需检查中心点所在格子里的候选矩形
        @SuppressWarnings("unchecked")
        List<Integer>[] grid = new List[GRID * GRID];
        double[] all = g.all();
        double spanX = Math.max(all[2] - all[0], 1e-9);
        double spanY = Math.max(all[3] - all[1], 1e-9);
        for (int r = 0; r < m; r++) {
            double[] b = rects.get(r).box();
            int x0 = clamp((int) ((b[0] - all[0]) / spanX * GRID), 0, GRID - 1);
            int x1 = clamp((int) ((b[2] - all[0]) / spanX * GRID), 0, GRID - 1);
            int y0 = clamp((int) ((b[1] - all[1]) / spanY * GRID), 0, GRID - 1);
            int y1 = clamp((int) ((b[3] - all[1]) / spanY * GRID), 0, GRID - 1);
            for (int yy = y0; yy <= y1; yy++) {
                for (int xx = x0; xx <= x1; xx++) {
                    int key = yy * GRID + xx;
                    if (grid[key] == null) {
                        grid[key] = new ArrayList<>(2);
                    }
                    grid[key].add(r);
                }
            }
        }

        double[] boxes = g.boxes();
        for (int i = 0; i < n; i++) {
            double cx = (boxes[4 * i] + boxes[4 * i + 2]) / 2;
            double cy = (boxes[4 * i + 1] + boxes[4 * i + 3]) / 2;
            int gx = clamp((int) ((cx - all[0]) / spanX * GRID), 0, GRID - 1);
            int gy = clamp((int) ((cy - all[1]) / spanY * GRID), 0, GRID - 1);
            List<Integer> candidates = grid[gy * GRID + gx];
            int best = -1;
            double bestArea = Double.MAX_VALUE;
            if (candidates != null) {
                for (int r : candidates) {
                    double[] b = rects.get(r).box();
                    if (cx >= b[0] && cx <= b[2] && cy >= b[1] && cy <= b[3]) {
                        double area = (b[2] - b[0]) * (b[3] - b[1]);
                        if (area < bestArea) {
                            bestArea = area;
                            best = r;
                        }
                    }
                }
            }
            if (best >= 0) {
                buckets[best].add(i);
            } else {
                overflow.add(i);
            }
        }

        List<Rect> effective = new ArrayList<>(rects);
        List<List<Integer>> groups = new ArrayList<>(Arrays.asList(buckets));
        // 分区模式已覆盖整个坐标范围，理论上不会有框外图元；图框/视口模式才单独列出框外图元
        boolean allowOverflow = !MODE_CLUSTER.equals(mode) && !MODE_LAYER.equals(mode);
        if (allowOverflow && !overflow.isEmpty()
                && (overflow.size() >= 50 || overflow.size() > n * 0.01)) {
            effective.add(new Rect(bboxOf(es, g, toArray(overflow)),
                    "框外图元 / 未归类", "overflow", "框外"));
            groups.add(overflow);
        } else if (!overflow.isEmpty()) {
            // 少量零散图元并入最大的一张，避免丢数据
            int largest = 0;
            for (int i = 1; i < groups.size(); i++) {
                if (groups.get(i).size() > groups.get(largest).size()) {
                    largest = i;
                }
            }
            if (!groups.isEmpty()) {
                groups.get(largest).addAll(overflow);
            }
        }

        List<SheetDef> sheets = new ArrayList<>();
        int order = 1;
        for (int r = 0; r < effective.size(); r++) {
            List<Integer> idx = groups.get(r);
            if (idx.isEmpty()) {
                continue;
            }
            Rect rect = effective.get(r);
            int[] arr = new int[idx.size()];
            for (int k = 0; k < arr.length; k++) {
                arr[k] = idx.get(k);
            }
            String name = rect.name() != null && !rect.name().isBlank()
                    ? rect.name()
                    : "图纸 " + String.format(Locale.ROOT, "%02d", order)
                    + titleSuffix(es, arr, rect.box());
            double[] bbox = rect.box() != null ? rect.box() : bboxOf(es, g, arr);
            sheets.add(new SheetDef("s" + (order - 1), name, bbox, rect.source(), rect.label(), arr));
            order++;
            if (sheets.size() >= MAX_SHEETS) {
                break;
            }
        }
        if (sheets.isEmpty()) {
            return single(es, MODE_NONE, "拆分结果为空，已按整图显示");
        }
        return new SplitResult(List.copyOf(sheets), mode, notice);
    }

    // ------------------------------------------------------------------ 策略：布局视口

    private static List<Rect> layoutRects(List<LayoutInfo> layouts, Geom g) {
        List<Rect> out = new ArrayList<>();
        int index = 1;
        for (LayoutInfo info : layouts) {
            List<double[]> rects = info.viewportRects();
            if (rects == null || rects.isEmpty()) {
                continue;
            }
            double minX = Double.MAX_VALUE, minY = Double.MAX_VALUE;
            double maxX = -Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
            for (double[] r : rects) {
                minX = Math.min(minX, r[0]);
                minY = Math.min(minY, r[1]);
                maxX = Math.max(maxX, r[2]);
                maxY = Math.max(maxY, r[3]);
            }
            if (minX > maxX || (maxX - minX) <= 0 || (maxY - minY) <= 0) {
                continue;
            }
            String name = info.name() == null || info.name().isBlank()
                    ? "布局 " + String.format(Locale.ROOT, "%02d", index) : info.name();
            out.add(new Rect(new double[]{minX, minY, maxX, maxY}, name,
                    "layout", "布局视口"));
            index++;
        }
        return out.size() <= MAX_SHEETS ? out : out.subList(0, MAX_SHEETS);
    }

    // ------------------------------------------------------------------ 策略：图框

    private static List<Rect> findFrames(List<EntityDto> es, Geom g) {
        double[] all = g.all();
        double[] boxes = g.boxes();
        double w = all[2] - all[0];
        double h = all[3] - all[1];
        double longest = Math.max(w, h);
        if (longest <= 0) {
            return List.of();
        }
        // 20 张图横排时单张宽约 0.05*W，阈值要足够小；再用「占整图面积比」滤掉标题栏小格
        double minSide = longest * 0.02;
        double totalArea = Math.max(w * h, 1e-9);
        double minArea = totalArea * 0.002;
        List<Rect> found = new ArrayList<>();
        boolean hasFrameLayerCandidate = false;
        for (int i = 0; i < g.n(); i++) {
            EntityDto e = es.get(i);
            if (!"POLYLINE".equals(e.type()) || !e.closed()) {
                continue;
            }
            List<double[]> pts = e.points();
            if (pts.size() < 4 || pts.size() > 12) {
                continue;
            }
            double bw = boxes[4 * i + 2] - boxes[4 * i];
            double bh = boxes[4 * i + 3] - boxes[4 * i + 1];
            if (bw < minSide || bh < minSide || bw * bh < minArea) {
                continue;
            }
            double ratio = bw / bh;
            if (ratio < 0.2 || ratio > 6) {
                continue;
            }
            if (!rectLike(pts, boxes[4 * i], boxes[4 * i + 1], boxes[4 * i + 2], boxes[4 * i + 3])) {
                continue;
            }
            double score = (bw * bh) / totalArea;
            if (isFrameLayer(e.layer())) {
                score += 10;
                hasFrameLayerCandidate = true;
            }
            if (standardSheetRatio(ratio)) {
                score += 0.5;
            }
            found.add(new Rect(new double[]{boxes[4 * i], boxes[4 * i + 1], boxes[4 * i + 2], boxes[4 * i + 3]},
                    null, "frame", "图框", score));
        }
        // LINE 拼出的图框来自图框专用图层，置信度等同最高
        List<Rect> lineFrames = findLineFrames(es, g, minSide, minArea);
        for (Rect r : lineFrames) {
            found.add(new Rect(r.box(), r.name(), r.source(), r.label(), r.score() + 10));
        }
        hasFrameLayerCandidate |= !lineFrames.isEmpty();

        // 有「图框图层」的候选时只信任它，避免把建筑外墙、家具、房间轮廓当成图框
        List<Rect> pool = found;
        if (hasFrameLayerCandidate) {
            pool = found.stream().filter(r -> r.score() >= 10).toList();
            if (pool.isEmpty()) {
                pool = found;
            }
        }

        // 先按置信度、再按面积降序：去掉外框套内框、以及近似重复的框
        List<Rect> ranked = new ArrayList<>(pool);
        ranked.sort(Comparator.comparingDouble(Rect::score).reversed()
                .thenComparing(Comparator.comparingDouble((Rect r) -> area(r.box())).reversed()));
        double tol = longest * 0.01;
        List<Rect> deduped = new ArrayList<>();
        for (Rect f : ranked) {
            boolean duplicate = false;
            for (Rect k : deduped) {
                boolean nested = contains(k.box(), f.box(), tol) || contains(f.box(), k.box(), tol);
                double ratio = Math.min(area(f.box()), area(k.box())) / Math.max(area(f.box()), area(k.box()));
                if (nested && ratio >= 0.70) {
                    duplicate = true;
                    break;
                }
                if (nearSame(f.box(), k.box(), tol)) {
                    duplicate = true;
                    break;
                }
            }
            if (!duplicate) {
                deduped.add(f);
            }
        }

        // 同一套图纸的图框尺寸相近、彼此并列不重叠；据此滤掉零星矩形
        double maxArea = 0;
        for (Rect r : deduped) {
            maxArea = Math.max(maxArea, area(r.box()));
        }
        List<Rect> kept = new ArrayList<>();
        for (Rect f : deduped) {
            if (area(f.box()) < maxArea * 0.08) {
                continue;
            }
            boolean overlaps = false;
            for (Rect k : kept) {
                double inter = intersection(f.box(), k.box());
                if (inter > Math.min(area(f.box()), area(k.box())) * 0.05) {
                    overlaps = true;
                    break;
                }
            }
            if (!overlaps) {
                kept.add(f);
                if (kept.size() >= MAX_SHEETS) {
                    break;
                }
            }
        }
        return kept;
    }

    /** A 系列图幅横放 ≈1.414、竖放 ≈0.707，加长图 ≈2~3。 */
    private static boolean standardSheetRatio(double r) {
        return (r > 1.30 && r < 1.55) || (r > 0.64 && r < 0.78) || (r > 1.9 && r < 3.2);
    }

    private static boolean nearSame(double[] a, double[] b, double tol) {
        return Math.abs(a[0] - b[0]) < tol && Math.abs(a[1] - b[1]) < tol
                && Math.abs(a[2] - b[2]) < tol && Math.abs(a[3] - b[3]) < tol;
    }

    private static double intersection(double[] a, double[] b) {
        double w = Math.min(a[2], b[2]) - Math.max(a[0], b[0]);
        double h = Math.min(a[3], b[3]) - Math.max(a[1], b[1]);
        return w <= 0 || h <= 0 ? 0 : w * h;
    }

    /**
     * 由 4 条正交 LINE 拼成的图框（老图纸 / 图框块被 EXPLODE 后的常见形态）。
     * 为了避免把墙体线误判成图框，只检查图层名带「图框 / TK / FRAME / TITLE」等特征的线。
     */
    private static List<Rect> findLineFrames(List<EntityDto> es, Geom g, double minSide, double minArea) {
        double tol = Math.max(minSide * 0.02, 1e-9);
        Map<Long, List<double[]>> horizontal = new HashMap<>();
        Map<Long, List<double[]>> vertical = new HashMap<>();
        for (int i = 0; i < g.n(); i++) {
            EntityDto e = es.get(i);
            if (!"LINE".equals(e.type()) || e.points().size() < 2 || !isFrameLayer(e.layer())) {
                continue;
            }
            double[] a = e.points().get(0);
            double[] b = e.points().get(1);
            if (Math.abs(a[1] - b[1]) <= tol && Math.abs(a[0] - b[0]) >= minSide) {
                double y = (a[1] + b[1]) / 2;
                horizontal.computeIfAbsent(Math.round(y / tol), k -> new ArrayList<>())
                        .add(new double[]{Math.min(a[0], b[0]), Math.max(a[0], b[0]), y});
            } else if (Math.abs(a[0] - b[0]) <= tol && Math.abs(a[1] - b[1]) >= minSide) {
                double x = (a[0] + b[0]) / 2;
                vertical.computeIfAbsent(Math.round(x / tol), k -> new ArrayList<>())
                        .add(new double[]{Math.min(a[1], b[1]), Math.max(a[1], b[1]), x});
            }
        }
        if (horizontal.size() < 2 || vertical.size() < 2) {
            return List.of();
        }
        List<Map.Entry<Long, List<double[]>>> xs = topCoords(vertical);
        List<Map.Entry<Long, List<double[]>>> ys = topCoords(horizontal);
        List<Rect> out = new ArrayList<>();
        for (int i = 0; i < xs.size(); i++) {
            double x1 = xs.get(i).getKey() * tol;
            for (int j = i + 1; j < xs.size(); j++) {
                double x2 = xs.get(j).getKey() * tol;
                if (x2 - x1 < minSide) {
                    continue;
                }
                for (int k = 0; k < ys.size(); k++) {
                    double y1 = ys.get(k).getKey() * tol;
                    for (int l = k + 1; l < ys.size(); l++) {
                        double y2 = ys.get(l).getKey() * tol;
                        if (y2 - y1 < minSide || (x2 - x1) * (y2 - y1) < minArea) {
                            continue;
                        }
                        double ratio = (x2 - x1) / (y2 - y1);
                        if (ratio < 0.2 || ratio > 6) {
                            continue;
                        }
                        if (covers(horizontal, ys.get(k).getKey(), x1, x2, tol)
                                && covers(horizontal, ys.get(l).getKey(), x1, x2, tol)
                                && covers(vertical, xs.get(i).getKey(), y1, y2, tol)
                                && covers(vertical, xs.get(j).getKey(), y1, y2, tol)) {
                            double[] box = {x1 - tol, y1 - tol, x2 + tol, y2 + tol};
                            out.add(new Rect(box, null, "frame", "图框"));
                            if (out.size() >= MAX_SHEETS) {
                                return out;
                            }
                        }
                    }
                }
            }
        }
        return out;
    }

    private static boolean isFrameLayer(String layer) {
        if (layer == null) {
            return false;
        }
        String upper = layer.toUpperCase(Locale.ROOT);
        for (String hint : FRAME_LAYER_HINTS) {
            if (upper.contains(hint.toUpperCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    /** 保留线段最多的坐标桶，避免 O(n²) 爆炸（图框边坐标种类通常很少）。 */
    private static List<Map.Entry<Long, List<double[]>>> topCoords(Map<Long, List<double[]>> map) {
        List<Map.Entry<Long, List<double[]>>> list = new ArrayList<>(map.entrySet());
        // 外框边最长，按总覆盖长度排序（而不是线段条数），避免被标题栏的短线段挤掉
        list.sort((a, b) -> Double.compare(totalLength(b.getValue()), totalLength(a.getValue())));
        List<Map.Entry<Long, List<double[]>>> top = list.size() > 30
                ? new ArrayList<>(list.subList(0, 30)) : new ArrayList<>(list);
        // 后续按 i<j 组合坐标对，必须保持坐标升序
        top.sort(Comparator.comparingLong(Map.Entry::getKey));
        return top;
    }

    private static double totalLength(List<double[]> segs) {
        double sum = 0;
        for (double[] s : segs) {
            sum += s[1] - s[0];
        }
        return sum;
    }

    private static boolean covers(Map<Long, List<double[]>> map, long key, double lo, double hi, double tol) {
        for (long k = key - 1; k <= key + 1; k++) {
            List<double[]> segs = map.get(k);
            if (segs == null) {
                continue;
            }
            for (double[] s : segs) {
                if (s[0] <= lo + tol && s[1] >= hi - tol) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 近似矩形：面积接近外接矩形、bbox 四边都有顶点、拐角数 4~8。 */
    private static boolean rectLike(List<double[]> pts, double minX, double minY, double maxX, double maxY) {
        double w = maxX - minX;
        double h = maxY - minY;
        if (w <= 0 || h <= 0) {
            return false;
        }
        double shoelace = 0;
        for (int i = 0; i < pts.size(); i++) {
            double[] a = pts.get(i);
            double[] b = pts.get((i + 1) % pts.size());
            shoelace += a[0] * b[1] - b[0] * a[1];
        }
        if (Math.abs(shoelace) / 2 < w * h * 0.90) {
            return false;
        }
        double tolX = w * 0.06 + 1e-9;
        double tolY = h * 0.06 + 1e-9;
        boolean left = false, right = false, bottom = false, top = false;
        for (double[] p : pts) {
            if (Math.abs(p[0] - minX) <= tolX) left = true;
            if (Math.abs(p[0] - maxX) <= tolX) right = true;
            if (Math.abs(p[1] - minY) <= tolY) bottom = true;
            if (Math.abs(p[1] - maxY) <= tolY) top = true;
        }
        if (!(left && right && bottom && top)) {
            return false;
        }
        List<double[]> q = new ArrayList<>(pts.size());
        double[] prev = null;
        for (double[] p : pts) {
            if (prev == null || Math.abs(p[0] - prev[0]) > 1e-9 || Math.abs(p[1] - prev[1]) > 1e-9) {
                q.add(p);
                prev = p;
            }
        }
        if (q.size() > 2 && Math.abs(q.get(0)[0] - q.get(q.size() - 1)[0]) < 1e-9
                && Math.abs(q.get(0)[1] - q.get(q.size() - 1)[1]) < 1e-9) {
            q.remove(q.size() - 1);
        }
        if (q.size() < 4 || q.size() > 10) {
            return false;
        }
        int corners = 0;
        double minLen = Math.max(w, h) * 0.02;
        for (int k = 0; k < q.size(); k++) {
            double[] a = q.get(k);
            double[] prevP = q.get((k - 1 + q.size()) % q.size());
            double[] nextP = q.get((k + 1) % q.size());
            double ux = a[0] - prevP[0], uy = a[1] - prevP[1];
            double vx = nextP[0] - a[0], vy = nextP[1] - a[1];
            double lu = Math.hypot(ux, uy), lv = Math.hypot(vx, vy);
            if (lu < minLen || lv < minLen) {
                continue;
            }
            double cos = (ux * vx + uy * vy) / (lu * lv);
            if (Math.acos(Math.max(-1, Math.min(1, cos))) > Math.toRadians(25)) {
                corners++;
            }
        }
        return corners >= 4 && corners <= 8;
    }

    // ------------------------------------------------------------------ 策略：空白间隔

    private static List<Rect> clusterRects(Geom g) {
        int bins = 256;
        double[] hx = new double[bins];
        double[] hy = new double[bins];
        double[] all = g.all();
        double[] boxes = g.boxes();
        double w = all[2] - all[0];
        double h = all[3] - all[1];
        if (w <= 0 || h <= 0) {
            return List.of();
        }
        for (int i = 0; i < g.n(); i++) {
            double cx = (boxes[4 * i] + boxes[4 * i + 2]) / 2;
            double cy = (boxes[4 * i + 1] + boxes[4 * i + 3]) / 2;
            hx[clamp((int) ((cx - all[0]) / w * bins), 0, bins - 1)] += 1;
            hy[clamp((int) ((cy - all[1]) / h * bins), 0, bins - 1)] += 1;
        }
        List<Double> xCuts = findGaps(hx, bins);
        List<Double> yCuts = findGaps(hy, bins);
        if (xCuts.isEmpty() && yCuts.isEmpty()) {
            return List.of();
        }
        double[] xb = boundaries(all[0], all[2], w, xCuts, bins);
        double[] yb = boundaries(all[1], all[3], h, yCuts, bins);
        List<Rect> out = new ArrayList<>();
        for (int i = 0; i < xb.length - 1; i++) {
            for (int j = 0; j < yb.length - 1; j++) {
                out.add(new Rect(new double[]{xb[i], yb[j], xb[i + 1], yb[j + 1]},
                        null, "cluster", "空白间隔"));
            }
        }
        if (out.size() < 2 || out.size() > MAX_SHEETS) {
            return List.of();
        }
        // 每个区块都必须有实质内容：图内局部空白（房间、图例区）不能被当成图纸间隔
        int[] counts = new int[out.size()];
        for (int i = 0; i < g.n(); i++) {
            double cx = (boxes[4 * i] + boxes[4 * i + 2]) / 2;
            double cy = (boxes[4 * i + 1] + boxes[4 * i + 3]) / 2;
            for (int k = 0; k < out.size(); k++) {
                double[] b = out.get(k).box();
                if (cx >= b[0] && cx <= b[2] && cy >= b[1] && cy <= b[3]) {
                    counts[k]++;
                    break;
                }
            }
        }
        int nonEmpty = 0;
        int minimum = Integer.MAX_VALUE;
        for (int c : counts) {
            if (c > 0) {
                nonEmpty++;
                minimum = Math.min(minimum, c);
            }
        }
        if (nonEmpty < 2 || minimum < Math.max(20, (int) (g.n() * 0.03))) {
            return List.of();
        }
        return out;
    }

    /** 在投影直方图中找「深谷」：连续低计数区间，且两侧都要有真实内容。 */
    private static List<Double> findGaps(double[] hist, int bins) {
        double max = 0;
        for (double v : hist) {
            max = Math.max(max, v);
        }
        if (max <= 0) {
            return List.of();
        }
        // 不能强制下限 1：图元稀疏时单 bin 计数就是 1，会被整片误判成空白
        double quiet = max * 0.01;
        // 空白带至少占整幅宽度的 4%，避免把图内稀疏线条之间的间隙当成图纸间隔
        int minRun = Math.max(8, bins / 25);
        double[] prefix = new double[bins + 1];
        for (int i = 0; i < bins; i++) {
            prefix[i + 1] = prefix[i] + hist[i];
        }
        double total = prefix[bins];
        List<double[]> runs = new ArrayList<>();
        int start = -1;
        for (int i = 0; i <= bins; i++) {
            boolean low = i < bins && hist[i] <= quiet;
            if (low && start < 0) {
                start = i;
            } else if (!low && start >= 0) {
                if (i - start >= minRun) {
                    runs.add(new double[]{start, i});
                }
                start = -1;
            }
        }
        List<Double> cuts = new ArrayList<>();
        for (double[] run : runs) {
            int s = (int) run[0];
            int e = (int) run[1];
            double center = (s + e) / 2.0;
            if (center < bins * 0.02 || center > bins * 0.98) {
                continue;
            }
            if (!cuts.isEmpty() && center - cuts.get(cuts.size() - 1) < bins * 0.05) {
                continue;
            }
            // 切割线两侧都得有足够图元，否则只是图内空白
            if (prefix[s] < total * 0.05 || total - prefix[e] < total * 0.05) {
                continue;
            }
            boolean leftContent = false, rightContent = false;
            for (int j = Math.max(0, s - 12); j < s; j++) {
                if (hist[j] > max * 0.02) {
                    leftContent = true;
                    break;
                }
            }
            for (int j = e; j < Math.min(bins, e + 12); j++) {
                if (hist[j] > max * 0.02) {
                    rightContent = true;
                    break;
                }
            }
            if (leftContent && rightContent) {
                cuts.add(center);
                if (cuts.size() >= 11) {
                    break;
                }
            }
        }
        return cuts;
    }

    private static double[] boundaries(double lo, double hi, double span, List<Double> cuts, int bins) {
        double[] out = new double[cuts.size() + 2];
        out[0] = lo;
        for (int i = 0; i < cuts.size(); i++) {
            out[i + 1] = lo + span * cuts.get(i) / bins;
        }
        out[out.length - 1] = hi;
        return out;
    }

    // ------------------------------------------------------------------ 策略：按图层

    /** 图层之间坐标范围重叠，不能走空间归属，直接按图层下标分组。 */
    private static SplitResult layerSheets(List<EntityDto> es, Geom g) {
        Map<String, List<Integer>> groups = new LinkedHashMap<>();
        for (int i = 0; i < g.n(); i++) {
            String layer = es.get(i).layer();
            groups.computeIfAbsent(layer == null || layer.isBlank() ? "0" : layer, k -> new ArrayList<>()).add(i);
        }
        if (groups.size() < 2) {
            return single(es, MODE_NONE, "图纸只有一个图层，已按整图显示");
        }
        int threshold = Math.max(20, g.n() / 200);
        List<Map.Entry<String, List<Integer>>> entries = new ArrayList<>(groups.entrySet());
        entries.sort((a, b) -> Integer.compare(b.getValue().size(), a.getValue().size()));
        List<SheetDef> sheets = new ArrayList<>();
        List<Integer> others = new ArrayList<>();
        for (Map.Entry<String, List<Integer>> en : entries) {
            if (en.getValue().size() >= threshold && sheets.size() < 60) {
                int[] idx = toArray(en.getValue());
                sheets.add(new SheetDef("s" + sheets.size(), en.getKey(), bboxOf(es, g, idx),
                        "layer", "图层", idx));
            } else {
                others.addAll(en.getValue());
            }
        }
        if (!others.isEmpty()) {
            int[] idx = toArray(others);
            sheets.add(new SheetDef("s" + sheets.size(), "其他图层（" + others.size() + " 图元）",
                    bboxOf(es, g, idx), "layer", "图层", idx));
        }
        if (sheets.size() < 2) {
            return single(es, MODE_NONE, "按图层分组未得到多张图纸，已按整图显示");
        }
        return new SplitResult(List.copyOf(sheets), MODE_LAYER,
                String.format(Locale.ROOT, "按图层拆分为 %d 张（每层一张图，图元数过少的层已合并）", sheets.size()));
    }

    private static int[] toArray(List<Integer> list) {
        int[] arr = new int[list.size()];
        for (int i = 0; i < arr.length; i++) {
            arr[i] = list.get(i);
        }
        return arr;
    }

    // ------------------------------------------------------------------ 命名与排序

    /** 从上到下分行、每行从左到右编号，符合工程图纸的阅读顺序。 */
    private static List<Rect> sortByReadingOrder(List<Rect> rects) {
        if (rects.size() <= 1) {
            return new ArrayList<>(rects);
        }
        List<Rect> byY = new ArrayList<>(rects);
        byY.sort(Comparator.comparingDouble((Rect r) -> (r.box()[1] + r.box()[3]) / 2).reversed());
        double medianH = 0;
        for (Rect r : byY) {
            medianH += r.box()[3] - r.box()[1];
        }
        medianH /= byY.size();
        double tol = Math.max(medianH * 0.5, 1e-9);
        List<List<Rect>> rows = new ArrayList<>();
        for (Rect r : byY) {
            double cy = (r.box()[1] + r.box()[3]) / 2;
            List<Rect> target = null;
            for (List<Rect> row : rows) {
                double rowY = (row.get(0).box()[1] + row.get(0).box()[3]) / 2;
                if (Math.abs(rowY - cy) <= tol) {
                    target = row;
                    break;
                }
            }
            if (target == null) {
                target = new ArrayList<>();
                rows.add(target);
            }
            target.add(r);
        }
        List<Rect> out = new ArrayList<>(rects.size());
        for (List<Rect> row : rows) {
            row.sort(Comparator.comparingDouble(r -> (r.box()[0] + r.box()[2]) / 2));
            out.addAll(row);
        }
        return out;
    }

    /** 从图纸内的文字（优先标题栏关键词、右下角）推断图名。 */
    private static String titleSuffix(List<EntityDto> es, int[] idx, double[] box) {
        String best = null;
        double bestScore = -1;
        double w = box == null ? 0 : Math.max(box[2] - box[0], 1e-9);
        double h = box == null ? 0 : Math.max(box[3] - box[1], 1e-9);
        for (int i : idx) {
            EntityDto e = es.get(i);
            if (!"TEXT".equals(e.type()) || e.text() == null || e.points().isEmpty()) {
                continue;
            }
            String text = e.text().replaceAll("[\\r\\n]+", " ").trim();
            if (text.length() < 2 || text.length() > 60 || text.matches("[\\d\\s\\-_./]+")) {
                continue;
            }
            double score = Math.min(text.length(), 30) * 0.5;
            String upper = text.toUpperCase(Locale.ROOT);
            for (String hint : TITLE_HINTS) {
                if (upper.contains(hint.toUpperCase(Locale.ROOT))) {
                    score += 40;
                    break;
                }
            }
            double[] p = e.points().get(0);
            if (w > 0 && h > 0) {
                // 标题栏一般在右下，给右下角文字加分
                score += 12 * (p[0] - box[0]) / w;
                score += 12 * (box[3] - p[1]) / h;
            }
            if (score > bestScore) {
                bestScore = score;
                best = text;
            }
        }
        return best == null ? "" : " · " + best;
    }

    // ------------------------------------------------------------------ 几何工具

    private static Geom geometry(List<EntityDto> es) {
        int n = es.size();
        double[] boxes = new double[n * 4];
        double minX = Double.MAX_VALUE, minY = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
        for (int i = 0; i < n; i++) {
            EntityDto e = es.get(i);
            double a = Double.MAX_VALUE, b = Double.MAX_VALUE, c = -Double.MAX_VALUE, d = -Double.MAX_VALUE;
            for (double[] p : e.points()) {
                if (p.length < 2) {
                    continue;
                }
                a = Math.min(a, p[0]);
                b = Math.min(b, p[1]);
                c = Math.max(c, p[0]);
                d = Math.max(d, p[1]);
            }
            Double r = e.radius();
            if (r != null && r > 0 && !e.points().isEmpty()) {
                double[] p = e.points().get(0);
                a = Math.min(a, p[0] - r);
                b = Math.min(b, p[1] - r);
                c = Math.max(c, p[0] + r);
                d = Math.max(d, p[1] + r);
            }
            if (a > c) {
                a = b = c = d = 0;
            }
            boxes[4 * i] = a;
            boxes[4 * i + 1] = b;
            boxes[4 * i + 2] = c;
            boxes[4 * i + 3] = d;
            minX = Math.min(minX, a);
            minY = Math.min(minY, b);
            maxX = Math.max(maxX, c);
            maxY = Math.max(maxY, d);
        }
        double[] all = minX > maxX ? null : new double[]{minX, minY, maxX, maxY};
        return new Geom(boxes, all, n);
    }

    private static double[] bboxOf(List<EntityDto> es, Geom g, int[] idx) {
        double minX = Double.MAX_VALUE, minY = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
        double[] boxes = g.boxes();
        for (int i : idx) {
            minX = Math.min(minX, boxes[4 * i]);
            minY = Math.min(minY, boxes[4 * i + 1]);
            maxX = Math.max(maxX, boxes[4 * i + 2]);
            maxY = Math.max(maxY, boxes[4 * i + 3]);
        }
        return minX > maxX ? g.all() : new double[]{minX, minY, maxX, maxY};
    }

    private static double area(double[] b) {
        return Math.max(1e-9, (b[2] - b[0]) * (b[3] - b[1]));
    }

    private static boolean contains(double[] outer, double[] inner, double tol) {
        return inner[0] >= outer[0] - tol && inner[1] >= outer[1] - tol
                && inner[2] <= outer[2] + tol && inner[3] <= outer[3] + tol;
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
