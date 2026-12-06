package com.example.cad2model.model;

import java.util.List;

/**
 * DXF 图纸空间布局（Layout）。由 BLOCKS 段中 {@code *Paper_Space*} 块推断得到。
 *
 * @param name           展示用布局名（优先取块内标题栏文字）
 * @param blockName      原始块名，如 {@code *Paper_Space1}
 * @param viewportRects  该布局各视口在模型空间的可见矩形 [minX,minY,maxX,maxY]，可能为空
 */
public record LayoutInfo(String name, String blockName, List<double[]> viewportRects) {
}
