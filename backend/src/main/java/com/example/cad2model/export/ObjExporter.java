package com.example.cad2model.export;

import com.example.cad2model.model.MeshPayload;

import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** Wavefront OBJ 导出（仅几何，顶点法线随顶点一起输出）。 */
public final class ObjExporter {

    private ObjExporter() {
    }

    public static byte[] export(MeshPayload mesh, String name) {
        StringBuilder sb = new StringBuilder(1 << 16);
        sb.append("# exported by cad2model\n");
        sb.append("o ").append(sanitize(name)).append('\n');

        float[] p = mesh.positions();
        for (int i = 0; i + 2 < p.length; i += 3) {
            sb.append("v ").append(fmt(p[i])).append(' ').append(fmt(p[i + 1])).append(' ')
                    .append(fmt(p[i + 2])).append('\n');
        }
        float[] n = mesh.normals();
        for (int i = 0; i + 2 < n.length; i += 3) {
            sb.append("vn ").append(fmt(n[i])).append(' ').append(fmt(n[i + 1])).append(' ')
                    .append(fmt(n[i + 2])).append('\n');
        }
        int[] idx = mesh.indices();
        for (int i = 0; i + 2 < idx.length; i += 3) {
            int a = idx[i] + 1;
            int b = idx[i + 1] + 1;
            int c = idx[i + 2] + 1;
            sb.append("f ").append(a).append("//").append(a)
                    .append(' ').append(b).append("//").append(b)
                    .append(' ').append(c).append("//").append(c).append('\n');
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static String fmt(float v) {
        return String.format(Locale.ROOT, "%.5f", v);
    }

    private static String sanitize(String name) {
        String base = name == null || name.isBlank() ? "cad_model" : name;
        return base.replaceAll("[^A-Za-z0-9_.-]", "_");
    }
}
