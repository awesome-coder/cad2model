package com.example.cad2model.service;

import com.example.cad2model.model.EntityDto;
import com.example.cad2model.model.MeshPayload;
import com.example.cad2model.model.MeshRequest;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 二维图元 -> 三维建筑体量。
 *
 * <p>建模规则（建筑风格，支持多层与门窗开洞）：</p>
 * <ul>
 *   <li>WALL/墙 图层：按墙中心线生成有厚度的墙体；闭合墙线按“墙环”处理，不再拉成实心体块；</li>
 *   <li>WINDOW/DOOR/门窗 图层：不直接建模，而是作为洞口切割墙体；窗生成窗台/过梁/玻璃/窗框，门生成过梁/门板；</li>
 *   <li>其他闭合多段线 / 圆：按轮廓拉伸成体块（家具、柱等）；</li>
 *   <li>楼板：优先取 SLAB/楼板 图层的闭合轮廓，否则取最外层墙环；每层楼板单独生成；</li>
 *   <li>楼层：同一张平面按 {@code floors} 堆叠，每层层高为 {@code height}；</li>
 *   <li>3DFACE / SOLID：直接作为三角面进入网格；TEXT / POINT：跳过。</li>
 * </ul>
 */
@Service
public class ExtrusionService {

    private static final double EPS = 1e-7;
    private static final int MAX_FLOORS = 200;
    private static final double DEFAULT_SLAB_MM = 200;

    /** 门窗洞口相对尺寸（mm），最终按图纸单位换算。 */
    private static final double WINDOW_SILL_MM = 900;
    private static final double WINDOW_HEAD_MM = 2400;
    private static final double DOOR_HEAD_MM = 2100;
    private static final double FRAME_WIDTH_MM = 60;
    private static final double MIN_OPENING_MM = 300;

    public MeshPayload build(List<EntityDto> entities, MeshRequest request, double unitToMm, int defaultCurveSegments) {
        return build(entities, request, unitToMm, defaultCurveSegments, 0);
    }

    public MeshPayload build(List<EntityDto> entities, MeshRequest request, double unitToMm,
                             int defaultCurveSegments, long maxTriangles) {
        MeshRequest req = (request == null
                ? new MeshRequest(null, null, null, null, null)
                : request).withDefaults(defaultCurveSegments);

        double factor = unitToMm <= 0 ? 1.0 : unitToMm;
        double storeyHeight = Math.max(0.001, req.height()) / factor;
        int floors = Math.max(1, Math.min(MAX_FLOORS, req.floors() == null ? 1 : req.floors()));
        double slabThickness = Math.max(0, req.slabThickness() == null ? DEFAULT_SLAB_MM : req.slabThickness()) / factor;
        slabThickness = Math.min(slabThickness, storeyHeight * 0.35);
        double baseZ = req.baseElevation() / factor;
        int segments = Math.max(8, Math.min(512, req.curveSegments()));

        Set<String> layerFilter = (req.layers() == null || req.layers().isEmpty())
                ? null : new HashSet<>(req.layers());

        List<EntityDto> active = new ArrayList<>();
        for (EntityDto e : entities) {
            if (layerFilter == null || layerFilter.contains(e.layer())) {
                active.add(e);
            }
        }
        // 有明确墙图层时，只把建筑结构层送进三维；家具、设备、标注等图层只参与 2D
        boolean hasWallLayers = active.stream().anyMatch(e -> isWallLayer(e.layer()));

        // 门窗先收集为洞口，墙体建模时按洞口打断
        List<Opening> openings = collectOpenings(active, factor);
        // 闭合墙线：识别内外墙，同时作为楼板轮廓
        List<WallLoop> wallLoops = classifyWallLoops(active);
        Map<EntityDto, WallLoop> loopByEntity = new IdentityHashMap<>();
        for (WallLoop loop : wallLoops) {
            loopByEntity.put(loop.entity(), loop);
        }
        List<List<double[]>> slabs = slabLoops(active, wallLoops, thickness(req, factor));

        MeshBuilder mb = new MeshBuilder(maxTriangles);
        int solids = 0;
        int walls = 0;
        int faces = 0;
        int skipped = 0;
        int slabCount = 0;
        Set<String> skippedTypes = new LinkedHashSet<>();

        for (int floor = 0; floor < floors && !mb.isTruncated(); floor++) {
            double z0 = baseZ + floor * storeyHeight;
            double z1 = z0 + storeyHeight;
            boolean ground = floor == 0;

            if (slabThickness > EPS) {
                for (List<double[]> slab : slabs) {
                    if (mb.isTruncated()) {
                        break;
                    }
                    if (addPrism(mb, slab, z0, z0 + slabThickness,
                            MeshBuilder.COLOR_SLAB_EDGE, MeshBuilder.COLOR_SLAB, MeshBuilder.COLOR_BOTTOM)) {
                        slabCount++;
                    }
                }
            }

            for (EntityDto e : active) {
                if (mb.isTruncated()) {
                    break;
                }
                if (isOpeningLayer(e.layer())) {
                    continue;
                }
                if (isWallLayer(e.layer())) {
                    if (ground) {
                        walls++;
                    }
                    buildWallEntity(mb, e, loopByEntity.get(e), thickness(req, factor),
                            z0, z1, ground, openings, factor);
                    continue;
                }
                if (isSlabLayer(e.layer()) && "POLYLINE".equals(e.type()) && e.closed()) {
                    continue;
                }
                if (hasWallLayers && !isStructureLayer(e.layer())) {
                    continue;
                }
                switch (e.type()) {
                    case "FACE3D" -> {
                        if (ground) {
                            if (addFace(mb, e)) {
                                faces++;
                            } else {
                                skipped++;
                            }
                        }
                    }
                    case "LINE" -> {
                        if (e.points().size() >= 2 && addWall(mb, e.points(), thickness(req, factor),
                                z0, z1, MeshBuilder.COLOR_WALL)) {
                            if (ground) {
                                walls++;
                            }
                        }
                    }
                    case "POLYLINE" -> {
                        if (e.closed() && e.points().size() >= 3) {
                            float[] color = isColumnLayer(e.layer())
                                    ? MeshBuilder.COLOR_COLUMN : MeshBuilder.COLOR_WALL;
                            if (addPrism(mb, e.points(), z0, z1, color,
                                    MeshBuilder.COLOR_TOP, MeshBuilder.COLOR_BOTTOM) && ground) {
                                solids++;
                            }
                        } else if (e.points().size() >= 2) {
                            if (addWall(mb, e.points(), thickness(req, factor),
                                    z0, z1, MeshBuilder.COLOR_WALL) && ground) {
                                walls++;
                            }
                        }
                    }
                    case "CIRCLE" -> {
                        double r = e.radius() == null ? 0 : e.radius();
                        if (r > EPS && !e.points().isEmpty()) {
                            float[] color = isColumnLayer(e.layer())
                                    ? MeshBuilder.COLOR_COLUMN : MeshBuilder.COLOR_WALL;
                            if (addPrism(mb, circlePoints(e.points().get(0), r, segments), z0, z1, color,
                                    MeshBuilder.COLOR_TOP, MeshBuilder.COLOR_BOTTOM) && ground) {
                                solids++;
                            }
                        }
                    }
                    case "ARC" -> {
                        double r = e.radius() == null ? 0 : e.radius();
                        if (r > EPS && ground) {
                            if (addWall(mb, arcPoints(e.points().get(0), r,
                                    e.startAngle() == null ? 0 : e.startAngle(),
                                    e.endAngle() == null ? 0 : e.endAngle(), segments),
                                    thickness(req, factor), z0, z1, MeshBuilder.COLOR_WALL)) {
                                walls++;
                            }
                        }
                    }
                    default -> {
                        if (ground) {
                            skipped++;
                            skippedTypes.add(e.type());
                        }
                    }
                }
            }
        }

        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("heightMm", round(req.height()));
        stats.put("floors", floors);
        stats.put("totalHeightMm", round(req.height() * floors));
        stats.put("slabThicknessMm", round(req.slabThickness()));
        stats.put("solids", solids);
        stats.put("walls", walls);
        stats.put("slabs", slabCount);
        stats.put("openings", openings.size());
        stats.put("faces", faces);
        stats.put("skipped", skipped);
        stats.put("layers", layerFilter == null ? "ALL" : String.join(",", layerFilter));
        if (!skippedTypes.isEmpty()) {
            stats.put("skippedTypes", String.join(",", skippedTypes));
        }
        if (mb.isTruncated()) {
            stats.put("truncated", true);
            stats.put("triangleLimit", maxTriangles);
            stats.put("notice", "三角面达到上限，模型已截断；请减少楼层、关闭部分图层或调大 cad.max-triangles");
        }
        return mb.build(stats);
    }

    private static double thickness(MeshRequest req, double factor) {
        return Math.max(0.001, req.thickness()) / factor;
    }

    // ---------------------------------------------------------------- 门窗洞口

    /** 洞口：二维包围盒 + 类型（门/窗）+ 主方向（1 水平、2 竖直、0 不限）。 */
    private record Opening(double minX, double minY, double maxX, double maxY, boolean door, int axis) {
    }

    private static List<Opening> collectOpenings(List<EntityDto> active, double factor) {
        List<Opening> out = new ArrayList<>();
        for (EntityDto e : active) {
            if (!isOpeningLayer(e.layer())) {
                continue;
            }
            double[] box = openingBBox(e);
            if (box == null) {
                continue;
            }
            double w = box[2] - box[0];
            double h = box[3] - box[1];
            double min = MIN_OPENING_MM / factor;
            if (Math.max(w, h) < min) {
                continue;
            }
            int axis = 0;
            if (w > h * 2) {
                axis = 1;
            } else if (h > w * 2) {
                axis = 2;
            }
            out.add(new Opening(box[0], box[1], box[2], box[3], isDoorLayer(e.layer()), axis));
        }
        return out;
    }

    private static double[] openingBBox(EntityDto e) {
        if ("ARC".equals(e.type()) && e.radius() != null && e.radius() > 0 && !e.points().isEmpty()) {
            return arcBBox(e);
        }
        return RegionFilter.bboxOf(e);
    }

    /** ARC 的真实包围盒：端点 + 弧段内经过的 0/90/180/270 度点。 */
    private static double[] arcBBox(EntityDto e) {
        double[] c = e.points().get(0);
        double r = e.radius();
        double start = normAngle(e.startAngle() == null ? 0 : e.startAngle());
        double end = normAngle(e.endAngle() == null ? 360 : e.endAngle());
        if (end <= start) {
            end += 360;
        }
        double minX = Double.MAX_VALUE;
        double minY = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE;
        double maxY = -Double.MAX_VALUE;
        double[] angles = {start, end, 0, 90, 180, 270, 360};
        for (double a : angles) {
            if (a + EPS < start || a - EPS > end) {
                continue;
            }
            double rad = Math.toRadians(a);
            double x = c[0] + r * Math.cos(rad);
            double y = c[1] + r * Math.sin(rad);
            minX = Math.min(minX, x);
            minY = Math.min(minY, y);
            maxX = Math.max(maxX, x);
            maxY = Math.max(maxY, y);
        }
        return new double[]{minX, minY, maxX, maxY};
    }

    private static double normAngle(double deg) {
        double a = deg % 360;
        if (a < 0) {
            a += 360;
        }
        return a;
    }

    private record OpenInterval(double d0, double d1, boolean door) {
    }

    private static List<OpenInterval> intervalsFor(List<double[]> pts, double[] cum,
                                                   List<Opening> openings, double thickness, double factor) {
        double margin = thickness * 0.75;
        double minWidth = Math.max(MIN_OPENING_MM / factor, 1e-3);
        List<OpenInterval> raw = new ArrayList<>();
        for (Opening o : openings) {
            double[][] corners = {
                    {o.minX, o.minY}, {o.maxX, o.minY}, {o.maxX, o.maxY}, {o.minX, o.maxY}};
            for (int i = 0; i + 1 < pts.size(); i++) {
                double[] a = pts.get(i);
                double[] b = pts.get(i + 1);
                double dx = b[0] - a[0];
                double dy = b[1] - a[1];
                double len = Math.hypot(dx, dy);
                if (len < EPS) {
                    continue;
                }
                if (o.axis == 1 && Math.abs(dy) > Math.abs(dx) * 0.6) {
                    continue;
                }
                if (o.axis == 2 && Math.abs(dx) > Math.abs(dy) * 0.6) {
                    continue;
                }
                double ux = dx / len;
                double uy = dy / len;
                // 法线方向只留 thickness 的容差，切线方向精确投影，避免洞口被额外放大
                double nx = -uy;
                double ny = ux;
                double minD = Double.MAX_VALUE;
                double maxD = -Double.MAX_VALUE;
                double minN = Double.MAX_VALUE;
                double maxN = -Double.MAX_VALUE;
                for (double[] c : corners) {
                    double d = c[0] * ux + c[1] * uy;
                    double n = c[0] * nx + c[1] * ny;
                    minD = Math.min(minD, d);
                    maxD = Math.max(maxD, d);
                    minN = Math.min(minN, n);
                    maxN = Math.max(maxN, n);
                }
                double wallN = a[0] * nx + a[1] * ny;
                if (wallN < minN - margin || wallN > maxN + margin) {
                    continue;
                }
                double u0 = a[0] * ux + a[1] * uy;
                double u1 = b[0] * ux + b[1] * uy;
                double overlap0 = Math.max(u0, minD);
                double overlap1 = Math.min(u1, maxD);
                if (overlap1 - overlap0 < minWidth) {
                    continue;
                }
                double d0 = cum[i] + (overlap0 - u0);
                double d1 = cum[i] + (overlap1 - u0);
                raw.add(new OpenInterval(d0, d1, o.door()));
            }
        }
        raw.sort(Comparator.comparingDouble(OpenInterval::d0));
        List<OpenInterval> merged = new ArrayList<>();
        for (OpenInterval cur : raw) {
            if (!merged.isEmpty()) {
                OpenInterval last = merged.get(merged.size() - 1);
                if (cur.d0() <= last.d1() + 1e-4) {
                    merged.set(merged.size() - 1, new OpenInterval(last.d0(),
                            Math.max(last.d1(), cur.d1()), last.door() || cur.door()));
                    continue;
                }
            }
            merged.add(cur);
        }
        return merged;
    }

    // ---------------------------------------------------------------- 墙体

    private record WallLoop(EntityDto entity, List<double[]> ring, boolean outer) {
    }

    private static List<WallLoop> classifyWallLoops(List<EntityDto> active) {
        List<WallLoop> loops = new ArrayList<>();
        for (EntityDto e : active) {
            if (!isWallLayer(e.layer()) || !"POLYLINE".equals(e.type()) || !e.closed()
                    || e.points().size() < 3) {
                continue;
            }
            List<double[]> ring = dedupe(e.points(), true);
            if (ring.size() >= 3) {
                loops.add(new WallLoop(e, ring, false));
            }
        }
        for (int i = 0; i < loops.size(); i++) {
            WallLoop loop = loops.get(i);
            double area = Math.abs(Triangulator.signedArea(loop.ring()));
            double[] p = centroid(loop.ring());
            boolean outer = true;
            for (int j = 0; j < loops.size(); j++) {
                if (i == j) {
                    continue;
                }
                WallLoop other = loops.get(j);
                double otherArea = Math.abs(Triangulator.signedArea(other.ring()));
                if (otherArea > area + EPS && pointInPolygon(p, other.ring())) {
                    outer = false;
                    break;
                }
            }
            if (outer) {
                loops.set(i, new WallLoop(loop.entity(), loop.ring(), true));
            }
        }
        return loops;
    }

    private static List<List<double[]>> slabLoops(List<EntityDto> active, List<WallLoop> wallLoops,
                                                  double wallThickness) {
        List<List<double[]>> explicit = new ArrayList<>();
        for (EntityDto e : active) {
            if (isSlabLayer(e.layer()) && "POLYLINE".equals(e.type()) && e.closed() && e.points().size() >= 3) {
                List<double[]> ring = dedupe(e.points(), true);
                if (ring.size() >= 3) {
                    explicit.add(ring);
                }
            }
        }
        if (!explicit.isEmpty()) {
            return explicit;
        }
        List<List<double[]>> out = new ArrayList<>();
        double expand = wallThickness * 0.95;
        for (WallLoop loop : wallLoops) {
            if (loop.outer()) {
                // 楼板略微挑出墙面，形成参考图里每层的水平楼板线脚
                out.add(offsetPolygon(loop.ring(), expand));
            }
        }
        return out;
    }

    /** 多边形沿外法线等距外扩（斜接），用于楼板挑檐。 */
    private static List<double[]> offsetPolygon(List<double[]> ring, double distance) {
        int n = ring.size();
        if (n < 3 || distance <= EPS) {
            return ring;
        }
        boolean ccw = Triangulator.signedArea(ring) > 0;
        List<double[]> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            double[] prev = ring.get((i + n - 1) % n);
            double[] cur = ring.get(i);
            double[] next = ring.get((i + 1) % n);
            double[] n1 = outwardNormal(prev, cur, ccw);
            double[] n2 = outwardNormal(cur, next, ccw);
            double mx = n1[0] + n2[0];
            double my = n1[1] + n2[1];
            double len = Math.hypot(mx, my);
            if (len < 1e-9) {
                out.add(new double[]{cur[0] + n1[0] * distance, cur[1] + n1[1] * distance});
                continue;
            }
            mx /= len;
            my /= len;
            double cos = mx * n1[0] + my * n1[1];
            double scale = cos < 0.2 ? 5.0 : 1.0 / cos;
            out.add(new double[]{cur[0] + mx * distance * scale, cur[1] + my * distance * scale});
        }
        return out;
    }

    private static double[] outwardNormal(double[] a, double[] b, boolean ccw) {
        double dx = b[0] - a[0];
        double dy = b[1] - a[1];
        double len = Math.hypot(dx, dy);
        if (len < EPS) {
            return new double[]{0, 1};
        }
        return ccw
                ? new double[]{dy / len, -dx / len}
                : new double[]{-dy / len, dx / len};
    }

    private static void buildWallEntity(MeshBuilder mb, EntityDto e, WallLoop loop, double thickness,
                                        double z0, double z1, boolean ground, List<Opening> openings,
                                        double factor) {
        if (loop != null) {
            List<double[]> ring = loop.ring();
            float[] color = isCurtainWallLayer(e.layer())
                    ? MeshBuilder.COLOR_CURTAIN
                    : loop.outer()
                    ? (ground ? MeshBuilder.COLOR_WALL_BASE : MeshBuilder.COLOR_WALL_OUTER)
                    : MeshBuilder.COLOR_WALL;
            for (int i = 0; i < ring.size(); i++) {
                List<double[]> edge = new ArrayList<>(2);
                edge.add(ring.get(i));
                edge.add(ring.get((i + 1) % ring.size()));
                buildWallWithOpenings(mb, edge, thickness, z0, z1, color, openings, factor);
            }
            return;
        }
        float[] wallColor = isCurtainWallLayer(e.layer())
                ? MeshBuilder.COLOR_CURTAIN : MeshBuilder.COLOR_WALL;
        if ("POLYLINE".equals(e.type()) && !e.closed() && e.points().size() >= 2) {
            buildWallWithOpenings(mb, e.points(), thickness, z0, z1, wallColor, openings, factor);
            return;
        }
        if ("LINE".equals(e.type()) && e.points().size() >= 2) {
            buildWallWithOpenings(mb, e.points(), thickness, z0, z1, wallColor, openings, factor);
            return;
        }
        if ("ARC".equals(e.type()) && e.radius() != null && e.radius() > 0) {
            buildWallWithOpenings(mb, arcPoints(e.points().get(0), e.radius(),
                    e.startAngle() == null ? 0 : e.startAngle(),
                    e.endAngle() == null ? 0 : e.endAngle(), 48),
                    thickness, z0, z1, MeshBuilder.COLOR_WALL, openings, factor);
            return;
        }
        if ("CIRCLE".equals(e.type()) && e.radius() != null && e.radius() > 0) {
            List<double[]> ring = circlePoints(e.points().get(0), e.radius(), 48);
            for (int i = 0; i < ring.size(); i++) {
                List<double[]> edge = new ArrayList<>(2);
                edge.add(ring.get(i));
                edge.add(ring.get((i + 1) % ring.size()));
                buildWallWithOpenings(mb, edge, thickness, z0, z1, MeshBuilder.COLOR_WALL, openings, factor);
            }
        }
    }

    private static void buildWallWithOpenings(MeshBuilder mb, List<double[]> centerline, double thickness,
                                              double z0, double z1, float[] color,
                                              List<Opening> openings, double factor) {
        List<double[]> pts = dedupe(centerline, false);
        if (pts.size() < 2) {
            return;
        }
        double[] cum = cumulative(pts);
        double total = cum[cum.length - 1];
        List<OpenInterval> intervals = intervalsFor(pts, cum, openings, thickness, factor);
        if (intervals.isEmpty()) {
            addWall(mb, pts, thickness, z0, z1, color);
            return;
        }
        double height = z1 - z0;
        double cursor = 0;
        for (OpenInterval interval : intervals) {
            double d0 = Math.max(0, Math.min(total, interval.d0()));
            double d1 = Math.max(0, Math.min(total, interval.d1()));
            if (d1 - d0 < EPS) {
                continue;
            }
            if (d0 > cursor + EPS) {
                addWall(mb, subPolyline(pts, cum, cursor, d0), thickness, z0, z1, color);
            }
            List<double[]> opening = subPolyline(pts, cum, d0, d1);
            if (opening.size() >= 2) {
                double panelZ0;
                double panelZ1;
                if (interval.door()) {
                    double head = Math.min(DOOR_HEAD_MM / factor, height * 0.8);
                    if (height - head > EPS) {
                        addWall(mb, opening, thickness, z0 + head, z1, color);
                    }
                    panelZ0 = z0;
                    panelZ1 = z0 + head;
                } else {
                    double sill = Math.min(WINDOW_SILL_MM / factor, height * 0.35);
                    double head = Math.min(WINDOW_HEAD_MM / factor, height * 0.85);
                    if (head <= sill + 0.2) {
                        sill = height * 0.25;
                        head = height * 0.75;
                    }
                    if (sill > EPS) {
                        addWall(mb, opening, thickness, z0, z0 + sill, color);
                    }
                    if (height - head > EPS) {
                        addWall(mb, opening, thickness, z0 + head, z1, color);
                    }
                    panelZ0 = z0 + sill;
                    panelZ1 = z0 + head;
                }
                addOpeningPanel(mb, opening, panelZ0, panelZ1, thickness, interval.door(), factor);
            }
            cursor = Math.max(cursor, d1);
        }
        if (cursor < total - EPS) {
            addWall(mb, subPolyline(pts, cum, cursor, total), thickness, z0, z1, color);
        }
    }

    private static void addOpeningPanel(MeshBuilder mb, List<double[]> pts, double z0, double z1,
                                        double thickness, boolean door, double factor) {
        if (pts.size() < 2 || z1 - z0 <= EPS) {
            return;
        }
        double[] a = pts.get(0);
        double[] b = pts.get(pts.size() - 1);
        double dx = b[0] - a[0];
        double dy = b[1] - a[1];
        double len = Math.hypot(dx, dy);
        if (len < EPS) {
            return;
        }
        double[] dir = {dx / len, dy / len};
        double[] normal = {-dir[1], dir[0]};
        if (door) {
            mb.addQuad(at(a, z0), at(b, z0), at(b, z1), at(a, z1), MeshBuilder.COLOR_DOOR);
            return;
        }
        mb.addQuad(at(a, z0), at(b, z0), at(b, z1), at(a, z1), MeshBuilder.COLOR_GLASS);
        double fw = Math.min(FRAME_WIDTH_MM / factor, len * 0.2);
        double depth = thickness * 0.9;
        if (z1 - z0 <= fw * 2.5 || fw < EPS) {
            return;
        }
        double midX = (a[0] + b[0]) / 2;
        double midY = (a[1] + b[1]) / 2;
        addBox(mb, new double[]{midX, midY}, dir, normal, len, depth, z1 - fw, z1, MeshBuilder.COLOR_FRAME);
        addBox(mb, new double[]{midX, midY}, dir, normal, len, depth, z0, z0 + fw, MeshBuilder.COLOR_FRAME);
        addBox(mb, new double[]{a[0] + dir[0] * fw / 2, a[1] + dir[1] * fw / 2},
                dir, normal, fw, depth, z0 + fw, z1 - fw, MeshBuilder.COLOR_FRAME);
        addBox(mb, new double[]{b[0] - dir[0] * fw / 2, b[1] - dir[1] * fw / 2},
                dir, normal, fw, depth, z0 + fw, z1 - fw, MeshBuilder.COLOR_FRAME);
        // 窗中竖梃与横档，避免整面大玻璃，接近参考图的窗格
        int panes = Math.max(1, (int) Math.round(len / (1200.0 / factor)));
        for (int i = 1; i < panes; i++) {
            double t = (double) i / panes;
            addBox(mb, new double[]{a[0] + dir[0] * len * t, a[1] + dir[1] * len * t},
                    dir, normal, fw * 0.6, depth, z0 + fw, z1 - fw, MeshBuilder.COLOR_FRAME);
        }
        double transomZ = z0 + (z1 - z0) * 0.62;
        addBox(mb, new double[]{midX, midY}, dir, normal, len, depth,
                transomZ - fw * 0.4, transomZ + fw * 0.4, MeshBuilder.COLOR_FRAME);
    }

    private static void addBox(MeshBuilder mb, double[] center, double[] dir, double[] normal,
                               double width, double depth, double z0, double z1, float[] color) {
        double hw = width / 2;
        double hd = depth / 2;
        List<double[]> rect = new ArrayList<>(4);
        rect.add(new double[]{center[0] - dir[0] * hw - normal[0] * hd,
                center[1] - dir[1] * hw - normal[1] * hd});
        rect.add(new double[]{center[0] + dir[0] * hw - normal[0] * hd,
                center[1] + dir[1] * hw - normal[1] * hd});
        rect.add(new double[]{center[0] + dir[0] * hw + normal[0] * hd,
                center[1] + dir[1] * hw + normal[1] * hd});
        rect.add(new double[]{center[0] - dir[0] * hw + normal[0] * hd,
                center[1] - dir[1] * hw + normal[1] * hd});
        addPrism(mb, rect, z0, z1, color, color, color);
    }

    // ---------------------------------------------------------------- 通用几何

    private static List<double[]> subPolyline(List<double[]> pts, double[] cum, double d0, double d1) {
        List<double[]> out = new ArrayList<>();
        if (d1 - d0 < EPS) {
            return out;
        }
        out.add(pointAtDistance(pts, cum, d0));
        for (int i = 1; i < pts.size() - 1; i++) {
            if (cum[i] > d0 + EPS && cum[i] < d1 - EPS) {
                out.add(pts.get(i));
            }
        }
        out.add(pointAtDistance(pts, cum, d1));
        return dedupe(out, false);
    }

    private static double[] pointAtDistance(List<double[]> pts, double[] cum, double d) {
        if (d <= 0) {
            return pts.get(0);
        }
        double total = cum[cum.length - 1];
        if (d >= total) {
            return pts.get(pts.size() - 1);
        }
        for (int i = 1; i < pts.size(); i++) {
            if (d <= cum[i]) {
                double seg = cum[i] - cum[i - 1];
                double t = seg < EPS ? 0 : (d - cum[i - 1]) / seg;
                return new double[]{
                        pts.get(i - 1)[0] + (pts.get(i)[0] - pts.get(i - 1)[0]) * t,
                        pts.get(i - 1)[1] + (pts.get(i)[1] - pts.get(i - 1)[1]) * t};
            }
        }
        return pts.get(pts.size() - 1);
    }

    private static double[] cumulative(List<double[]> pts) {
        double[] cum = new double[pts.size()];
        for (int i = 1; i < pts.size(); i++) {
            cum[i] = cum[i - 1] + Math.hypot(pts.get(i)[0] - pts.get(i - 1)[0],
                    pts.get(i)[1] - pts.get(i - 1)[1]);
        }
        return cum;
    }

    private static double[] centroid(List<double[]> ring) {
        double x = 0;
        double y = 0;
        for (double[] p : ring) {
            x += p[0];
            y += p[1];
        }
        return new double[]{x / ring.size(), y / ring.size()};
    }

    private static boolean pointInPolygon(double[] p, List<double[]> poly) {
        boolean inside = false;
        for (int i = 0, j = poly.size() - 1; i < poly.size(); j = i++) {
            double[] a = poly.get(i);
            double[] b = poly.get(j);
            if (((a[1] > p[1]) != (b[1] > p[1]))
                    && p[0] < (b[0] - a[0]) * (p[1] - a[1]) / (b[1] - a[1]) + a[0]) {
                inside = !inside;
            }
        }
        return inside;
    }

    // ---------------------------------------------------------------- 图层识别

    private static boolean isWallLayer(String layer) {
        String l = upper(layer);
        return l.contains("WALL") || l.contains("墙") || l.contains("PARTITION") || l.contains("隔断");
    }

    private static boolean isOpeningLayer(String layer) {
        String l = upper(layer);
        return l.contains("WINDOW") || l.contains("DOOR") || l.contains("窗") || l.contains("门")
                || l.contains("GLAZ") || l.contains("CURTAIN") || l.contains("幕墙");
    }

    private static boolean isDoorLayer(String layer) {
        String l = upper(layer);
        return l.contains("DOOR") || l.contains("门");
    }

    private static boolean isSlabLayer(String layer) {
        String l = upper(layer);
        return l.contains("SLAB") || l.contains("楼板") || l.contains("FLOOR_SLAB") || l.contains("DECK");
    }

    private static boolean isColumnLayer(String layer) {
        String l = upper(layer);
        return l.contains("COLUMN") || l.contains("柱");
    }

    private static boolean isCurtainWallLayer(String layer) {
        String l = upper(layer);
        return l.contains("幕墙") || l.contains("CURTAIN");
    }

    private static boolean isStructureLayer(String layer) {
        return isWallLayer(layer) || isSlabLayer(layer) || isColumnLayer(layer);
    }

    private static String upper(String s) {
        return s == null ? "" : s.toUpperCase(Locale.ROOT);
    }

    // ---------------------------------------------------------------- 建模单元

    private static boolean addFace(MeshBuilder mb, EntityDto e) {
        List<double[]> pts = e.points();
        if (pts.size() < 3) {
            return false;
        }
        double[][] p = new double[pts.size()][];
        for (int i = 0; i < pts.size(); i++) {
            p[i] = to3(pts.get(i));
        }
        if (p.length == 3) {
            mb.addTriangle(p[0], p[1], p[2], MeshBuilder.COLOR_FACE);
        } else {
            mb.addQuad(p[0], p[1], p[2], p[3], MeshBuilder.COLOR_FACE);
        }
        return true;
    }

    /** 闭合轮廓 -> 棱柱（顶/底盖 + 侧面）。 */
    private static boolean addPrism(MeshBuilder mb, List<double[]> outline, double z0, double z1,
                                    float[] sideColor, float[] topColor, float[] bottomColor) {
        List<double[]> ring = dedupe(outline, true);
        if (ring.size() < 3 || z1 - z0 <= EPS) {
            return false;
        }
        for (int[] tri : Triangulator.triangulate(ring)) {
            double[] a = ring.get(tri[0]);
            double[] b = ring.get(tri[1]);
            double[] c = ring.get(tri[2]);
            mb.addTriangle(at(a, z1), at(b, z1), at(c, z1), topColor);
            mb.addTriangle(at(a, z0), at(c, z0), at(b, z0), bottomColor);
        }
        int n = ring.size();
        for (int i = 0; i < n; i++) {
            double[] a = ring.get(i);
            double[] b = ring.get((i + 1) % n);
            double dx = b[0] - a[0];
            double dy = b[1] - a[1];
            double len = Math.hypot(dx, dy);
            if (len < EPS) {
                continue;
            }
            double[] outward = {dy / len, -dx / len, 0};
            mb.addQuadOriented(at(a, z0), at(b, z0), at(b, z1), at(a, z1), outward, sideColor);
        }
        return true;
    }

    /** 墙中心线 -> 有厚度的墙体（左右侧面 + 顶底 + 端头封口）。 */
    private static boolean addWall(MeshBuilder mb, List<double[]> centerline, double thickness,
                                   double z0, double z1, float[] color) {
        List<double[]> pts = dedupe(centerline, false);
        if (pts.size() < 2 || z1 - z0 <= EPS) {
            return false;
        }
        int n = pts.size();
        double half = thickness / 2.0;
        double[][] left = new double[n][];
        double[][] right = new double[n][];
        for (int i = 0; i < n; i++) {
            double[] m = miterNormal(pts, i);
            left[i] = new double[]{pts.get(i)[0] + m[0] * half, pts.get(i)[1] + m[1] * half};
            right[i] = new double[]{pts.get(i)[0] - m[0] * half, pts.get(i)[1] - m[1] * half};
        }
        for (int i = 0; i < n - 1; i++) {
            double[] a = pts.get(i);
            double[] b = pts.get(i + 1);
            double dx = b[0] - a[0];
            double dy = b[1] - a[1];
            double len = Math.hypot(dx, dy);
            if (len < EPS) {
                continue;
            }
            double[] outLeft = {-dy / len, dx / len, 0};
            double[] outRight = {dy / len, -dx / len, 0};
            mb.addQuadOriented(at(left[i], z0), at(left[i + 1], z0), at(left[i + 1], z1), at(left[i], z1),
                    outLeft, color);
            mb.addQuadOriented(at(right[i], z0), at(right[i + 1], z0), at(right[i + 1], z1), at(right[i], z1),
                    outRight, color);
            mb.addQuadOriented(at(left[i], z1), at(left[i + 1], z1), at(right[i + 1], z1), at(right[i], z1),
                    MeshBuilder.UP, MeshBuilder.COLOR_TOP);
            mb.addQuadOriented(at(left[i], z0), at(right[i], z0), at(right[i + 1], z0), at(left[i + 1], z0),
                    MeshBuilder.DOWN, MeshBuilder.COLOR_BOTTOM);
        }
        double[] first = pts.get(0);
        double[] second = pts.get(1);
        double[] last = pts.get(n - 1);
        double[] prev = pts.get(n - 2);
        double[] startDir = normalize(first[0] - second[0], first[1] - second[1]);
        double[] endDir = normalize(last[0] - prev[0], last[1] - prev[1]);
        mb.addQuadOriented(at(left[0], z0), at(right[0], z0), at(right[0], z1), at(left[0], z1),
                new double[]{startDir[0], startDir[1], 0}, color);
        mb.addQuadOriented(at(left[n - 1], z0), at(right[n - 1], z0), at(right[n - 1], z1), at(left[n - 1], z1),
                new double[]{endDir[0], endDir[1], 0}, color);
        return true;
    }

    // ---------------------------------------------------------------- 几何工具

    private static double[] miterNormal(List<double[]> pts, int i) {
        int n = pts.size();
        double[] n0 = i > 0 ? leftNormal(pts.get(i - 1), pts.get(i)) : null;
        double[] n1 = i < n - 1 ? leftNormal(pts.get(i), pts.get(i + 1)) : null;
        if (n0 == null && n1 == null) {
            return new double[]{0, 1};
        }
        if (n0 == null) {
            return n1;
        }
        if (n1 == null) {
            return n0;
        }
        double mx = n0[0] + n1[0];
        double my = n0[1] + n1[1];
        double len = Math.hypot(mx, my);
        if (len < 1e-9) {
            return n0;
        }
        mx /= len;
        my /= len;
        double cos = mx * n0[0] + my * n0[1];
        double scale = cos < 0.2 ? 5.0 : 1.0 / cos;
        return new double[]{mx * scale, my * scale};
    }

    private static double[] leftNormal(double[] a, double[] b) {
        double dx = b[0] - a[0];
        double dy = b[1] - a[1];
        double len = Math.hypot(dx, dy);
        if (len < EPS) {
            return new double[]{0, 1};
        }
        return new double[]{-dy / len, dx / len};
    }

    private static double[] normalize(double x, double y) {
        double len = Math.hypot(x, y);
        return len < EPS ? new double[]{0, 1} : new double[]{x / len, y / len};
    }

    private static double[] at(double[] p, double z) {
        return new double[]{p[0], p[1], z};
    }

    private static double[] to3(double[] p) {
        return new double[]{p[0], p[1], p.length > 2 ? p[2] : 0};
    }

    private static List<double[]> dedupe(List<double[]> pts, boolean closed) {
        List<double[]> out = new ArrayList<>();
        for (double[] p : pts) {
            if (out.isEmpty() || Math.hypot(p[0] - out.get(out.size() - 1)[0],
                    p[1] - out.get(out.size() - 1)[1]) > EPS) {
                out.add(p);
            }
        }
        if (closed && out.size() > 2
                && Math.hypot(out.get(0)[0] - out.get(out.size() - 1)[0],
                out.get(0)[1] - out.get(out.size() - 1)[1]) < EPS) {
            out.remove(out.size() - 1);
        }
        return out;
    }

    private static List<double[]> circlePoints(double[] c, double r, int segments) {
        List<double[]> out = new ArrayList<>(segments);
        for (int i = 0; i < segments; i++) {
            double a = 2 * Math.PI * i / segments;
            out.add(new double[]{c[0] + r * Math.cos(a), c[1] + r * Math.sin(a)});
        }
        return out;
    }

    private static List<double[]> arcPoints(double[] c, double r, double startDeg, double endDeg, int segments) {
        double start = Math.toRadians(startDeg);
        double end = Math.toRadians(endDeg);
        if (end <= start) {
            end += Math.PI * 2;
        }
        double sweep = end - start;
        int steps = Math.max(2, (int) Math.ceil(segments * sweep / (Math.PI * 2)));
        List<double[]> out = new ArrayList<>(steps + 1);
        for (int i = 0; i <= steps; i++) {
            double a = start + sweep * i / steps;
            out.add(new double[]{c[0] + r * Math.cos(a), c[1] + r * Math.sin(a)});
        }
        return out;
    }

    private static double round(Double v) {
        return Math.round(v * 1000.0) / 1000.0;
    }
}
