package com.example.cad2model.model;

import java.util.Map;

/**
 * 三角网格载荷。所有顶点独立展开（非索引共享），便于平面着色与直接送入 BufferGeometry。
 * 每个三角形的 3 个顶点在 positions/normals/colors 中连续排列，indices 为 0..n-1。
 */
public record MeshPayload(
        float[] positions,
        float[] normals,
        float[] colors,
        int[] indices,
        int vertexCount,
        int triangleCount,
        /** [minX, minY, minZ, maxX, maxY, maxZ] */
        double[] bbox,
        Map<String, Object> stats
) {
}
