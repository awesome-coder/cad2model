package com.example.cad2model.service;

import com.example.cad2model.model.MeshPayload;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 三角形缓冲构建器。所有面使用平面法线，顶点不共享，便于 three.js 直接构建 BufferGeometry。
 */
public class MeshBuilder {

    // 建筑风格配色：暖白墙体、浅灰楼板、深色基座/柱、深色窗框与玻璃、木门
    public static final float[] COLOR_WALL = {0.91f, 0.90f, 0.87f};
    public static final float[] COLOR_WALL_OUTER = {0.86f, 0.85f, 0.82f};
    public static final float[] COLOR_WALL_BASE = {0.23f, 0.08f, 0.09f};
    public static final float[] COLOR_SLAB = {0.80f, 0.79f, 0.76f};
    public static final float[] COLOR_SLAB_EDGE = {0.62f, 0.62f, 0.60f};
    public static final float[] COLOR_GLASS = {0.04f, 0.10f, 0.14f};
    public static final float[] COLOR_FRAME = {0.13f, 0.14f, 0.16f};
    public static final float[] COLOR_DOOR = {0.33f, 0.19f, 0.11f};
    public static final float[] COLOR_COLUMN = {0.26f, 0.09f, 0.09f};
    public static final float[] COLOR_CURTAIN = {0.22f, 0.25f, 0.28f};
    public static final float[] COLOR_TOP = {0.92f, 0.91f, 0.88f};
    public static final float[] COLOR_BOTTOM = {0.28f, 0.29f, 0.31f};
    public static final float[] COLOR_FACE = {0.72f, 0.79f, 0.86f};
    public static final double[] UP = {0, 0, 1};
    public static final double[] DOWN = {0, 0, -1};

    private float[] positions = new float[3 * 1024];
    private int posCount;
    private float[] normals = new float[3 * 1024];
    private int normalCount;
    private float[] colors = new float[3 * 1024];
    private int colorCount;
    private int[] indices = new int[1024];
    private int indexCount;
    private int triangles;
    private final long maxTriangles;
    private boolean truncated;

    public MeshBuilder() {
        this(0);
    }

    /** @param maxTriangles 三角面上限，0 表示不限制；超限后 addTriangle 直接丢弃，避免超大图纸 OOM。 */
    public MeshBuilder(long maxTriangles) {
        this.maxTriangles = maxTriangles;
    }

    public boolean isTruncated() {
        return truncated;
    }

    private double minX = Double.MAX_VALUE;
    private double minY = Double.MAX_VALUE;
    private double minZ = Double.MAX_VALUE;
    private double maxX = -Double.MAX_VALUE;
    private double maxY = -Double.MAX_VALUE;
    private double maxZ = -Double.MAX_VALUE;

    public void addTriangle(double[] a, double[] b, double[] c, float[] color) {
        if (maxTriangles > 0 && triangles >= maxTriangles) {
            truncated = true;
            return;
        }
        double ux = b[0] - a[0];
        double uy = b[1] - a[1];
        double uz = b[2] - a[2];
        double vx = c[0] - a[0];
        double vy = c[1] - a[1];
        double vz = c[2] - a[2];
        double nx = uy * vz - uz * vy;
        double ny = uz * vx - ux * vz;
        double nz = ux * vy - uy * vx;
        double len = Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (len < 1e-12) {
            return;
        }
        nx /= len;
        ny /= len;
        nz /= len;
        addVertex(a, nx, ny, nz, color);
        addVertex(b, nx, ny, nz, color);
        addVertex(c, nx, ny, nz, color);
        triangles++;
    }

    /**
     * 以 expected 方向为外侧判定，自动修正绕序（保证面法线朝外）。
     */
    public void addQuadOriented(double[] a, double[] b, double[] c, double[] d,
                                double[] expected, float[] color) {
        double[] n = normal(a, b, c);
        if (n == null) {
            n = normal(a, c, d);
            if (n == null) {
                return;
            }
        }
        if (n[0] * expected[0] + n[1] * expected[1] + n[2] * expected[2] < 0) {
            addQuad(a, d, c, b, color);
        } else {
            addQuad(a, b, c, d, color);
        }
    }

    public void addQuad(double[] a, double[] b, double[] c, double[] d, float[] color) {
        addTriangle(a, b, c, color);
        addTriangle(a, c, d, color);
    }

    public int triangleCount() {
        return triangles;
    }

    public int vertexCount() {
        return posCount / 3;
    }

    private void addVertex(double[] p, double nx, double ny, double nz, float[] color) {
        ensurePos();
        positions[posCount++] = (float) p[0];
        positions[posCount++] = (float) p[1];
        positions[posCount++] = (float) p[2];
        normals[normalCount++] = (float) nx;
        normals[normalCount++] = (float) ny;
        normals[normalCount++] = (float) nz;
        colors[colorCount++] = color[0];
        colors[colorCount++] = color[1];
        colors[colorCount++] = color[2];
        ensureIndex();
        // 顶点按顺序独立展开，索引即顶点序号（0 基）。注意不能写成 indices[i++] = i，
        // 因为 Java 会先完成左侧自增再求右侧值，结果会整体偏移一位。
        indices[indexCount] = indexCount;
        indexCount++;

        if (p[0] < minX) minX = p[0];
        if (p[1] < minY) minY = p[1];
        if (p[2] < minZ) minZ = p[2];
        if (p[0] > maxX) maxX = p[0];
        if (p[1] > maxY) maxY = p[1];
        if (p[2] > maxZ) maxZ = p[2];
    }

    private static double[] normal(double[] a, double[] b, double[] c) {
        double ux = b[0] - a[0];
        double uy = b[1] - a[1];
        double uz = b[2] - a[2];
        double vx = c[0] - a[0];
        double vy = c[1] - a[1];
        double vz = c[2] - a[2];
        double nx = uy * vz - uz * vy;
        double ny = uz * vx - ux * vz;
        double nz = ux * vy - uy * vx;
        double len = Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (len < 1e-12) {
            return null;
        }
        return new double[]{nx / len, ny / len, nz / len};
    }

    private void ensurePos() {
        if (posCount + 3 > positions.length) {
            int size = Math.max(positions.length * 2, posCount + 3);
            positions = Arrays.copyOf(positions, size);
            normals = Arrays.copyOf(normals, size);
            colors = Arrays.copyOf(colors, size);
        }
    }

    private void ensureIndex() {
        if (indexCount + 1 > indices.length) {
            indices = Arrays.copyOf(indices, Math.max(indices.length * 2, indexCount + 1));
        }
    }

    public MeshPayload build(Map<String, Object> extraStats) {
        float[] p = Arrays.copyOf(positions, posCount);
        float[] n = Arrays.copyOf(normals, normalCount);
        float[] c = Arrays.copyOf(colors, colorCount);
        int[] i = Arrays.copyOf(indices, indexCount);
        double[] bbox = triangles == 0
                ? null
                : new double[]{minX, minY, minZ, maxX, maxY, maxZ};
        Map<String, Object> stats = new LinkedHashMap<>();
        if (extraStats != null) {
            stats.putAll(extraStats);
        }
        stats.put("triangles", triangles);
        stats.put("vertices", posCount / 3);
        return new MeshPayload(p, n, c, i, posCount / 3, triangles, bbox, stats);
    }
}
