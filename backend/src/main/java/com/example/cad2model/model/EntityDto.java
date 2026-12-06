package com.example.cad2model.model;

import java.util.List;

/**
 * 归一化后的 2D/3D 图元。前端 2D 渲染与后端 3D 拉伸共用同一份结构。
 *
 * <p>type 取值：LINE / POLYLINE / CIRCLE / ARC / TEXT / POINT / FACE3D。
 * points 中的坐标已统一为「图纸单位」，并根据 header 的 $INSUNITS 换算为毫米的系数由
 * {@link ParseResult#unitToMm()} 提供。</p>
 */
public record EntityDto(
        String type,
        String layer,
        String color,
        List<double[]> points,
        boolean closed,
        Double radius,
        Double startAngle,
        Double endAngle,
        String text,
        Double textHeight,
        Double rotation
) {

    public static EntityDto line(double[] a, double[] b, String layer, String color) {
        return new EntityDto("LINE", layer, color, List.of(a, b), false, null, null, null, null, null, null);
    }

    public static EntityDto polyline(List<double[]> pts, boolean closed, String layer, String color) {
        return new EntityDto("POLYLINE", layer, color, pts, closed, null, null, null, null, null, null);
    }

    public static EntityDto circle(double[] c, double r, String layer, String color) {
        return new EntityDto("CIRCLE", layer, color, List.of(c), false, r, null, null, null, null, null);
    }

    public static EntityDto arc(double[] c, double r, double start, double end, String layer, String color) {
        return new EntityDto("ARC", layer, color, List.of(c), false, r, start, end, null, null, null);
    }

    public static EntityDto text(double[] p, String text, double height, double rotation, String layer, String color) {
        return new EntityDto("TEXT", layer, color, List.of(p), false, null, null, null, text, height, rotation);
    }

    public static EntityDto point(double[] p, String layer, String color) {
        return new EntityDto("POINT", layer, color, List.of(p), false, null, null, null, null, null, null);
    }

    public static EntityDto face3d(List<double[]> pts, String layer, String color) {
        return new EntityDto("FACE3D", layer, color, pts, false, null, null, null, null, null, null);
    }
}
