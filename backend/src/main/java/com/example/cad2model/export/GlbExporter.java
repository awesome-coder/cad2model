package com.example.cad2model.export;

import com.example.cad2model.model.MeshPayload;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * 二进制 glTF 2.0（.glb）导出。
 * 结构：12 字节头 + JSON chunk + BIN chunk，两个 chunk 均按 4 字节对齐。
 * 顶点色写入 COLOR_0，材质双面渲染，便于任意查看器直接打开。
 */
public final class GlbExporter {

    private static final int FLOAT = 5126;
    private static final int UINT32 = 5125;
    private static final int ARRAY_BUFFER = 34962;
    private static final int ELEMENT_ARRAY_BUFFER = 34963;

    private GlbExporter() {
    }

    public static byte[] export(MeshPayload mesh) {
        float[] pos = mesh.positions();
        float[] nor = mesh.normals();
        float[] col = mesh.colors();
        int[] idx = mesh.indices();
        if (pos.length == 0) {
            throw new IllegalStateException("模型为空，无法导出 GLB");
        }

        int posBytes = pos.length * 4;
        int norBytes = nor.length * 4;
        int colBytes = col.length * 4;
        int idxBytes = idx.length * 4;
        int binLength = posBytes + norBytes + colBytes + idxBytes;

        ByteBuffer bin = ByteBuffer.allocate(binLength).order(ByteOrder.LITTLE_ENDIAN);
        for (float v : pos) {
            bin.putFloat(v);
        }
        for (float v : nor) {
            bin.putFloat(v);
        }
        for (float v : col) {
            bin.putFloat(v);
        }
        for (int v : idx) {
            bin.putInt(v);
        }

        double[] bbox = mesh.bbox() == null ? new double[]{0, 0, 0, 0, 0, 0} : mesh.bbox();
        int count = pos.length / 3;

        StringBuilder json = new StringBuilder(512);
        json.append("{\"asset\":{\"version\":\"2.0\",\"generator\":\"cad2model\"},")
                .append("\"scene\":0,\"scenes\":[{\"nodes\":[0]}],")
                .append("\"nodes\":[{\"mesh\":0,\"name\":\"cad_model\"}],")
                .append("\"meshes\":[{\"name\":\"cad_model\",\"primitives\":[{")
                .append("\"attributes\":{\"POSITION\":0,\"NORMAL\":1,\"COLOR_0\":2},")
                .append("\"indices\":3,\"material\":0,\"mode\":4}]}],")
                .append("\"materials\":[{\"name\":\"cad\",\"doubleSided\":true,")
                .append("\"pbrMetallicRoughness\":{\"baseColorFactor\":[1,1,1,1],")
                .append("\"metallicFactor\":0.05,\"roughnessFactor\":0.85}}],")
                .append("\"accessors\":[")
                .append(accessor(0, FLOAT, count, "VEC3", bbox))
                .append(',').append(accessor(1, FLOAT, count, "VEC3", null))
                .append(',').append(accessor(2, FLOAT, count, "VEC3", null))
                .append(',').append(accessor(3, UINT32, idx.length, "SCALAR", null))
                .append("],")
                .append("\"bufferViews\":[")
                .append(view(0, posBytes, ARRAY_BUFFER)).append(',')
                .append(view(posBytes, norBytes, ARRAY_BUFFER)).append(',')
                .append(view(posBytes + norBytes, colBytes, ARRAY_BUFFER)).append(',')
                .append(view(posBytes + norBytes + colBytes, idxBytes, ELEMENT_ARRAY_BUFFER))
                .append("],")
                .append("\"buffers\":[{\"byteLength\":").append(binLength).append("}]}");

        byte[] jsonBytes = json.toString().getBytes(StandardCharsets.UTF_8);
        int jsonPadding = (4 - jsonBytes.length % 4) % 4;
        int jsonChunkLength = jsonBytes.length + jsonPadding;
        int total = 12 + 8 + jsonChunkLength + 8 + binLength;

        ByteBuffer out = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN);
        out.putInt(0x46546C67);   // 'glTF'
        out.putInt(2);
        out.putInt(total);
        out.putInt(jsonChunkLength);
        out.putInt(0x4E4F534A);   // 'JSON'
        out.put(jsonBytes);
        for (int i = 0; i < jsonPadding; i++) {
            out.put((byte) 0x20);
        }
        out.putInt(binLength);
        out.putInt(0x004E4942);   // 'BIN'
        out.put(bin.array());
        return out.array();
    }

    private static String accessor(int bufferView, int componentType, int count, String type, double[] bbox) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"bufferView\":").append(bufferView)
                .append(",\"componentType\":").append(componentType)
                .append(",\"count\":").append(count)
                .append(",\"type\":\"").append(type).append('"');
        if (bbox != null) {
            sb.append(",\"min\":[").append(num(bbox[0])).append(',').append(num(bbox[1])).append(',')
                    .append(num(bbox[2])).append("]")
                    .append(",\"max\":[").append(num(bbox[3])).append(',').append(num(bbox[4])).append(',')
                    .append(num(bbox[5])).append(']');
        }
        return sb.append('}').toString();
    }

    private static String view(int offset, int length, int target) {
        return "{\"buffer\":0,\"byteOffset\":" + offset + ",\"byteLength\":" + length
                + ",\"target\":" + target + "}";
    }

    private static String num(double v) {
        return String.format(Locale.ROOT, "%.6f", v);
    }
}
