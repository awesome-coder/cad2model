package com.example.cad2model.service;

import com.example.cad2model.model.EntityDto;
import com.example.cad2model.web.ApiException;

import java.util.ArrayList;
import java.util.List;

/**
 * 三维框选区域裁剪。
 *
 * <p>用户在二维视图里拖出一个矩形后，只把与矩形相交的图元裁剪到矩形内再送进拉伸流程，
 * 从而在超大图纸上只建模关心的局部，显著减少三角面数与响应体积。</p>
 *
 * <p>裁剪规则：</p>
 * <ul>
 *   <li>LINE / 开放 POLYLINE：按线段裁剪到矩形，墙中心线可能在边界处被截断；跨越矩形再进入时拆成多段；</li>
 *   <li>闭合 POLYLINE：多边形按矩形做 Sutherland–Hodgman 裁剪，仍保持闭合，可正常拉伸成体块；</li>
 *   <li>CIRCLE / ARC：曲线裁剪较复杂，只要与矩形相交就整体保留（柱子可能略微伸出选区）；</li>
 *   <li>TEXT / POINT / FACE3D：原样保留，由拉伸服务按原规则处理。</li>
 * </ul>
 *
 * <p>区域坐标与 {@link EntityDto#points()} 一致，单位是图纸单位（通常为 mm），不是前端传入的毫米参数；
 * 前端 2D 视图的坐标可直接使用。</p>
 */
public final class RegionFilter {

    private static final double EPS = 1e-7;

    private RegionFilter() {
    }

    /**
     * 校验并归一化 region：[minX, minY, maxX, maxY]。
     *
     * @throws ApiException 400 当元素不是 4 个有限数字，或面积为 0
     */
    public static double[] normalize(List<Double> raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        if (raw.size() != 4) {
            throw ApiException.badRequest("region 需要 4 个数字：[minX, minY, maxX, maxY]");
        }
        double[] v = new double[4];
        for (int i = 0; i < 4; i++) {
            Double d = raw.get(i);
            if (d == null || !Double.isFinite(d)) {
                throw ApiException.badRequest("region 第 " + (i + 1) + " 个值必须是有限数字");
            }
            v[i] = d;
        }
        double minX = Math.min(v[0], v[2]);
        double maxX = Math.max(v[0], v[2]);
        double minY = Math.min(v[1], v[3]);
        double maxY = Math.max(v[1], v[3]);
        if (maxX - minX <= EPS || maxY - minY <= EPS) {
            throw ApiException.badRequest("region 面积必须大于 0，请重新框选");
        }
        return new double[]{minX, minY, maxX, maxY};
    }

    /** 把图元裁剪到区域矩形；region 为 null 时原样返回。 */
    public static List<EntityDto> clip(List<EntityDto> source, double[] region) {
        if (region == null) {
            return source;
        }
        List<EntityDto> out = new ArrayList<>();
        for (EntityDto e : source) {
            double[] box = bboxOf(e);
            if (box == null || !intersects(box, region)) {
                continue;
            }
            if (("LINE".equals(e.type()) || "POLYLINE".equals(e.type())) && e.points().size() >= 2) {
                if (e.closed() && e.points().size() >= 3) {
                    List<double[]> polygon = clipPolygon(e.points(), region);
                    if (polygon.size() >= 3 && Math.abs(area(polygon)) > EPS) {
                        out.add(EntityDto.polyline(polygon, true, e.layer(), e.color()));
                    }
                } else {
                    for (List<double[]> part : clipPolyline(e.points(), region)) {
                        if (part.size() < 2) {
                            continue;
                        }
                        out.add("LINE".equals(e.type()) && part.size() == 2
                                ? EntityDto.line(part.get(0), part.get(1), e.layer(), e.color())
                                : EntityDto.polyline(part, false, e.layer(), e.color()));
                    }
                }
            } else {
                // 圆/圆弧/文字/点/3D 面不裁几何，整体保留
                out.add(e);
            }
        }
        return out;
    }

    /** 图元的二维包围盒（圆/圆弧按整圆外扩），无坐标时返回 null。 */
    public static double[] bboxOf(EntityDto e) {
        double minX = Double.MAX_VALUE;
        double minY = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE;
        double maxY = -Double.MAX_VALUE;
        for (double[] p : e.points()) {
            if (p == null || p.length < 2) {
                continue;
            }
            if (!Double.isFinite(p[0]) || !Double.isFinite(p[1])) {
                continue;
            }
            minX = Math.min(minX, p[0]);
            minY = Math.min(minY, p[1]);
            maxX = Math.max(maxX, p[0]);
            maxY = Math.max(maxY, p[1]);
        }
        if (minX > maxX) {
            return null;
        }
        Double radius = e.radius();
        if (radius != null && radius > 0 && !e.points().isEmpty()) {
            double[] c = e.points().get(0);
            if (c != null && c.length >= 2) {
                minX = Math.min(minX, c[0] - radius);
                minY = Math.min(minY, c[1] - radius);
                maxX = Math.max(maxX, c[0] + radius);
                maxY = Math.max(maxY, c[1] + radius);
            }
        }
        return new double[]{minX, minY, maxX, maxY};
    }

    // ---------------------------------------------------------------- 线段裁剪

    /** 一条开放折线按矩形裁剪后可能变成多段（离开区域再进入）。 */
    private static List<List<double[]>> clipPolyline(List<double[]> pts, double[] region) {
        List<List<double[]>> parts = new ArrayList<>();
        List<double[]> current = new ArrayList<>();
        for (int i = 0; i + 1 < pts.size(); i++) {
            double[] seg = clipSegment(pts.get(i), pts.get(i + 1), region);
            if (seg == null) {
                flush(parts, current);
                continue;
            }
            double[] a = {seg[0], seg[1]};
            double[] b = {seg[2], seg[3]};
            if (current.isEmpty()) {
                current.add(a);
                current.add(b);
                continue;
            }
            double[] last = current.get(current.size() - 1);
            if (same(last, a)) {
                current.add(b);
            } else {
                flush(parts, current);
                current.add(a);
                current.add(b);
            }
        }
        flush(parts, current);
        return parts;
    }

    private static void flush(List<List<double[]>> parts, List<double[]> current) {
        if (current.size() >= 2) {
            parts.add(new ArrayList<>(current));
        }
        current.clear();
    }

    /** Liang–Barsky 线段裁剪，返回 [x0, y0, x1, y1]，完全在区域外时返回 null。 */
    private static double[] clipSegment(double[] p0, double[] p1, double[] r) {
        double dx = p1[0] - p0[0];
        double dy = p1[1] - p0[1];
        double t0 = 0.0;
        double t1 = 1.0;
        double[] p = {-dx, dx, -dy, dy};
        double[] q = {p0[0] - r[0], r[2] - p0[0], p0[1] - r[1], r[3] - p0[1]};
        for (int i = 0; i < 4; i++) {
            if (Math.abs(p[i]) < 1e-12) {
                if (q[i] < 0) {
                    return null;
                }
                continue;
            }
            double t = q[i] / p[i];
            if (p[i] < 0) {
                if (t > t1) {
                    return null;
                }
                if (t > t0) {
                    t0 = t;
                }
            } else {
                if (t < t0) {
                    return null;
                }
                if (t < t1) {
                    t1 = t;
                }
            }
        }
        if (t0 > t1) {
            return null;
        }
        double x0 = p0[0] + t0 * dx;
        double y0 = p0[1] + t0 * dy;
        double x1 = p0[0] + t1 * dx;
        double y1 = p0[1] + t1 * dy;
        if (Math.hypot(x1 - x0, y1 - y0) < EPS) {
            return null;
        }
        return new double[]{x0, y0, x1, y1};
    }

    // ---------------------------------------------------------------- 多边形裁剪

    /** Sutherland–Hodgman：凸矩形裁剪闭合多边形，结果仍是闭合多边形。 */
    private static List<double[]> clipPolygon(List<double[]> pts, double[] r) {
        List<double[]> poly = dedupe(new ArrayList<>(pts));
        if (poly.size() < 3) {
            return List.of();
        }
        poly = clipHalfPlane(poly, 0, r[0], true);
        poly = clipHalfPlane(poly, 0, r[2], false);
        poly = clipHalfPlane(poly, 1, r[1], true);
        poly = clipHalfPlane(poly, 1, r[3], false);
        return dedupe(poly);
    }

    private static List<double[]> clipHalfPlane(List<double[]> poly, int axis, double value, boolean keepGreater) {
        List<double[]> out = new ArrayList<>();
        if (poly.isEmpty()) {
            return out;
        }
        for (int i = 0; i < poly.size(); i++) {
            double[] cur = poly.get(i);
            double[] prev = poly.get((i + poly.size() - 1) % poly.size());
            boolean curIn = keepGreater ? cur[axis] >= value : cur[axis] <= value;
            boolean prevIn = keepGreater ? prev[axis] >= value : prev[axis] <= value;
            if (curIn) {
                if (!prevIn) {
                    out.add(intersect(prev, cur, axis, value));
                }
                out.add(cur);
            } else if (prevIn) {
                out.add(intersect(prev, cur, axis, value));
            }
        }
        return out;
    }

    private static double[] intersect(double[] a, double[] b, int axis, double value) {
        double da = a[axis] - value;
        double db = b[axis] - value;
        double denom = da - db;
        double t = Math.abs(denom) < 1e-12 ? 0 : da / denom;
        int len = Math.max(a.length, b.length);
        double[] p = new double[len];
        for (int i = 0; i < len; i++) {
            double av = i < a.length ? a[i] : 0;
            double bv = i < b.length ? b[i] : 0;
            p[i] = av + t * (bv - av);
        }
        return p;
    }

    private static List<double[]> dedupe(List<double[]> pts) {
        List<double[]> out = new ArrayList<>();
        for (double[] p : pts) {
            if (out.isEmpty() || !same(out.get(out.size() - 1), p)) {
                out.add(p);
            }
        }
        if (out.size() > 1 && same(out.get(0), out.get(out.size() - 1))) {
            out.remove(out.size() - 1);
        }
        return out;
    }

    private static double area(List<double[]> poly) {
        double sum = 0;
        for (int i = 0; i < poly.size(); i++) {
            double[] a = poly.get(i);
            double[] b = poly.get((i + 1) % poly.size());
            sum += a[0] * b[1] - b[0] * a[1];
        }
        return sum / 2;
    }

    private static boolean same(double[] a, double[] b) {
        return Math.abs(a[0] - b[0]) < 1e-6 && Math.abs(a[1] - b[1]) < 1e-6;
    }

    private static boolean intersects(double[] box, double[] region) {
        return box[2] >= region[0] && box[0] <= region[2]
                && box[3] >= region[1] && box[1] <= region[3];
    }
}
