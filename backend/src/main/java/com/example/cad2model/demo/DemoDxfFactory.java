package com.example.cad2model.demo;

/**
 * 内置示例图纸（mm）：一个 9m x 7m 的两居室平面，包含外墙、隔墙、窗、柱、门块引用与文字。
 * 用于「加载示例」按钮，同时也可作为 DXF 解析/建模的回归样本。
 */
public final class DemoDxfFactory {

    private DemoDxfFactory() {
    }

    public static String dxf() {
        StringBuilder sb = new StringBuilder(8192);
        header(sb);
        tables(sb);
        blocks(sb);
        entities(sb);
        sb.append("0\nEOF\n");
        return sb.toString();
    }

    private static void header(StringBuilder sb) {
        sb.append("0\nSECTION\n2\nHEADER\n");
        sb.append("9\n$ACADVER\n1\nAC1027\n");
        sb.append("9\n$INSUNITS\n70\n4\n");
        sb.append("9\n$EXTMIN\n10\n0.0\n20\n0.0\n30\n0.0\n");
        sb.append("9\n$EXTMAX\n10\n9000.0\n20\n7000.0\n30\n0.0\n");
        sb.append("0\nENDSEC\n");
    }

    private static void tables(StringBuilder sb) {
        sb.append("0\nSECTION\n2\nTABLES\n0\nTABLE\n2\nLAYER\n70\n7\n");
        layer(sb, "0", 7);
        layer(sb, "WALL", 5);
        layer(sb, "WINDOW", 4);
        layer(sb, "COLUMN", 1);
        layer(sb, "DOOR", 3);
        layer(sb, "TEXT", 2);
        layer(sb, "FURNITURE", 6);
        sb.append("0\nENDTAB\n0\nENDSEC\n");
    }

    private static void layer(StringBuilder sb, String name, int aci) {
        sb.append("0\nLAYER\n2\n").append(name).append("\n70\n0\n62\n").append(aci)
                .append("\n6\nCONTINUOUS\n");
    }

    private static void blocks(StringBuilder sb) {
        sb.append("0\nSECTION\n2\nBLOCKS\n");
        sb.append("0\nBLOCK\n8\n0\n2\nDOOR_900\n70\n0\n10\n0.0\n20\n0.0\n30\n0.0\n3\nDOOR_900\n1\n\n");
        // 门扇
        line(sb, "DOOR", 0, 0, 0, 900);
        // 开启弧线
        sb.append("0\nARC\n8\nDOOR\n10\n0.0\n20\n900.0\n30\n0.0\n40\n900.0\n50\n270.0\n51\n360.0\n");
        sb.append("0\nENDBLK\n");
        sb.append("0\nENDSEC\n");
    }

    private static void entities(StringBuilder sb) {
        sb.append("0\nSECTION\n2\nENTITIES\n");

        // 外墙（闭合，建模时成为环形体块）
        lwpolyline(sb, "WALL", true, new double[][]{
                {0, 0}, {9000, 0}, {9000, 7000}, {0, 7000}});

        // 内隔墙（开放多段线，建模时按厚度生成墙体）
        lwpolyline(sb, "WALL", false, new double[][]{{0, 4000}, {5200, 4000}});
        lwpolyline(sb, "WALL", false, new double[][]{{5200, 0}, {5200, 4000}});
        lwpolyline(sb, "WALL", false, new double[][]{{5200, 4600}, {9000, 4600}});

        // 窗（双线示意）
        line(sb, "WINDOW", 300, 7000, 3300, 7000);
        line(sb, "WINDOW", 300, 6900, 3300, 6900);
        line(sb, "WINDOW", 9000, 2000, 9000, 3800);

        // 柱
        circle(sb, "COLUMN", 600, 6000, 180);
        circle(sb, "COLUMN", 8400, 6000, 180);
        circle(sb, "COLUMN", 600, 600, 180);
        circle(sb, "COLUMN", 8400, 600, 180);

        // 门（块引用，验证 INSERT 展开）
        insert(sb, "DOOR_900", 900, 4000, 0);
        insert(sb, "DOOR_900", 5200, 4000, 90);

        // 家具示意
        lwpolyline(sb, "FURNITURE", true, new double[][]{{600, 1200}, {2600, 1200}, {2600, 2400}, {600, 2400}});
        lwpolyline(sb, "FURNITURE", true, new double[][]{{6200, 5000}, {8200, 5000}, {8200, 6400}, {6200, 6400}});
        circle(sb, "FURNITURE", 1600, 5200, 500);

        // 房间名
        text(sb, "TEXT", 1200, 3200, "客厅 LIVING", 260);
        text(sb, "TEXT", 6400, 3000, "主卧 BEDROOM", 260);
        text(sb, "TEXT", 6000, 6200, "书房 STUDY", 220);
        text(sb, "TEXT", 3200, 6600, "9.00m x 7.00m", 180);

        sb.append("0\nENDSEC\n");
    }

    private static void lwpolyline(StringBuilder sb, String layer, boolean closed, double[][] pts) {
        sb.append("0\nLWPOLYLINE\n8\n").append(layer).append("\n90\n").append(pts.length)
                .append("\n70\n").append(closed ? 1 : 0).append("\n");
        for (double[] p : pts) {
            sb.append("10\n").append(p[0]).append("\n20\n").append(p[1]).append("\n");
        }
    }

    private static void line(StringBuilder sb, String layer, double x1, double y1, double x2, double y2) {
        sb.append("0\nLINE\n8\n").append(layer)
                .append("\n10\n").append(x1).append("\n20\n").append(y1).append("\n30\n0.0")
                .append("\n11\n").append(x2).append("\n21\n").append(y2).append("\n31\n0.0\n");
    }

    private static void circle(StringBuilder sb, String layer, double cx, double cy, double r) {
        sb.append("0\nCIRCLE\n8\n").append(layer)
                .append("\n10\n").append(cx).append("\n20\n").append(cy).append("\n30\n0.0")
                .append("\n40\n").append(r).append("\n");
    }

    private static void insert(StringBuilder sb, String block, double x, double y, double rotation) {
        sb.append("0\nINSERT\n8\nDOOR\n2\n").append(block)
                .append("\n10\n").append(x).append("\n20\n").append(y).append("\n30\n0.0")
                .append("\n41\n1.0\n42\n1.0\n43\n1.0\n50\n").append(rotation).append("\n");
    }

    private static void text(StringBuilder sb, String layer, double x, double y, String content, double height) {
        sb.append("0\nTEXT\n8\n").append(layer)
                .append("\n10\n").append(x).append("\n20\n").append(y).append("\n30\n0.0")
                .append("\n40\n").append(height).append("\n1\n").append(content).append("\n");
    }
}
