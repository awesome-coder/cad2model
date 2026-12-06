package com.example.cad2model.model;

import java.util.List;

/**
 * 拉伸参数。长度单位统一为毫米，服务端按图纸单位自动换算。
 *
 * @param height        单层层高（墙/柱高度），默认 3000mm
 * @param thickness     开放多段线（墙中心线）的厚度，默认 240mm
 * @param baseElevation 首层底面标高，默认 0
 * @param curveSegments 圆/圆弧离散段数，null 表示取服务端配置
 * @param layers        参与建模的图层，null 表示全部图层
 * @param sheetId       只对该张拆分图纸建模，null / "all" 表示整张图
 * @param region        只拉伸该矩形区域内的图元，[minX, minY, maxX, maxY]，坐标单位与图纸一致；
 *                      null / 空数组表示整张图（不做区域限制）
 * @param floors        楼层数，默认 1；同一张平面按层高向上堆叠
 * @param slabThickness 楼板厚度（mm），默认 200；0 表示不生成楼板
 */
public record MeshRequest(
        Double height,
        Double thickness,
        Double baseElevation,
        Integer curveSegments,
        List<String> layers,
        String sheetId,
        List<Double> region,
        Integer floors,
        Double slabThickness
) {
    public MeshRequest(Double height, Double thickness, Double baseElevation,
                       Integer curveSegments, List<String> layers) {
        this(height, thickness, baseElevation, curveSegments, layers, null, null, null, null);
    }

    public MeshRequest(Double height, Double thickness, Double baseElevation,
                       Integer curveSegments, List<String> layers, String sheetId) {
        this(height, thickness, baseElevation, curveSegments, layers, sheetId, null, null, null);
    }

    public MeshRequest(Double height, Double thickness, Double baseElevation,
                       Integer curveSegments, List<String> layers, String sheetId, List<Double> region) {
        this(height, thickness, baseElevation, curveSegments, layers, sheetId, region, null, null);
    }

    public MeshRequest withDefaults(int defaultCurveSegments) {
        return new MeshRequest(
                height == null ? 3000d : height,
                thickness == null ? 240d : thickness,
                baseElevation == null ? 0d : baseElevation,
                curveSegments == null ? defaultCurveSegments : curveSegments,
                layers,
                sheetId,
                region,
                floors == null ? 1 : floors,
                slabThickness == null ? 200d : slabThickness);
    }
}
