package com.example.cad2model.service;

import java.util.ArrayList;
import java.util.List;

/**
 * 多边形三角化（耳切法 / Ear Clipping）。
 * 适用于简单多边形（可凹，不可自交、不可带洞）。顶点顺序任意，输出三角形均为逆时针。
 */
public final class Triangulator {

    private static final double EPS = 1e-10;

    private Triangulator() {
    }

    public static List<int[]> triangulate(List<double[]> polygon) {
        List<int[]> out = new ArrayList<>();
        int n = polygon.size();
        if (n < 3) {
            return out;
        }
        boolean ccw = signedArea(polygon) > 0;
        int[] v = new int[n];
        for (int i = 0; i < n; i++) {
            v[i] = ccw ? i : n - 1 - i;
        }
        int count = n;
        int guard = 0;
        while (count > 3 && guard++ < n * n) {
            boolean clipped = false;
            for (int i = 0; i < count; i++) {
                int i0 = v[(i + count - 1) % count];
                int i1 = v[i];
                int i2 = v[(i + 1) % count];
                if (!isEar(polygon, v, count, i0, i1, i2)) {
                    continue;
                }
                out.add(new int[]{i0, i1, i2});
                System.arraycopy(v, i + 1, v, i, count - i - 1);
                count--;
                clipped = true;
                break;
            }
            if (!clipped) {
                break;
            }
        }
        if (count == 3) {
            out.add(new int[]{v[0], v[1], v[2]});
        } else if (count > 3) {
            // 退化情况（自交/共线过多）：退化为扇形，保证仍有可用几何
            for (int i = 1; i < count - 1; i++) {
                out.add(new int[]{v[0], v[i], v[i + 1]});
            }
        }
        return out;
    }

    private static boolean isEar(List<double[]> poly, int[] v, int count, int i0, int i1, int i2) {
        double[] a = poly.get(i0);
        double[] b = poly.get(i1);
        double[] c = poly.get(i2);
        if (cross(a, b, c) <= 0) {
            return false;
        }
        for (int k = 0; k < count; k++) {
            int idx = v[k];
            if (idx == i0 || idx == i1 || idx == i2) {
                continue;
            }
            if (pointInTriangle(poly.get(idx), a, b, c)) {
                return false;
            }
        }
        return true;
    }

    private static boolean pointInTriangle(double[] p, double[] a, double[] b, double[] c) {
        double d1 = cross(a, b, p);
        double d2 = cross(b, c, p);
        double d3 = cross(c, a, p);
        return d1 >= -EPS && d2 >= -EPS && d3 >= -EPS;
    }

    private static double cross(double[] a, double[] b, double[] c) {
        return (b[0] - a[0]) * (c[1] - a[1]) - (b[1] - a[1]) * (c[0] - a[0]);
    }

    public static double signedArea(List<double[]> poly) {
        double sum = 0;
        for (int i = 0; i < poly.size(); i++) {
            double[] a = poly.get(i);
            double[] b = poly.get((i + 1) % poly.size());
            sum += a[0] * b[1] - b[0] * a[1];
        }
        return sum / 2;
    }
}
