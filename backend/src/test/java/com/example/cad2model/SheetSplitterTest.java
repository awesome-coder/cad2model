package com.example.cad2model;

import com.example.cad2model.dxf.DxfParser;
import com.example.cad2model.service.SheetDef;
import com.example.cad2model.service.SheetSplitter;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 一个 DXF 里多张图纸的识别与拆分。 */
class SheetSplitterTest {

    private static byte[] dxf(String entities) {
        return ("0\nSECTION\n2\nENTITIES\n" + entities + "0\nENDSEC\n0\nEOF\n")
                .getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] dxfWithBlocks(String blocks, String entities) {
        return ("0\nSECTION\n2\nBLOCKS\n" + blocks + "0\nENDSEC\n"
                + "0\nSECTION\n2\nENTITIES\n" + entities + "0\nENDSEC\n0\nEOF\n")
                .getBytes(StandardCharsets.UTF_8);
    }

    private static String rect(double x0, double y0, double x1, double y1, String layer) {
        return "0\nLWPOLYLINE\n8\n" + layer + "\n90\n4\n70\n1\n"
                + "10\n" + x0 + "\n20\n" + y0 + "\n"
                + "10\n" + x1 + "\n20\n" + y0 + "\n"
                + "10\n" + x1 + "\n20\n" + y1 + "\n"
                + "10\n" + x0 + "\n20\n" + y1 + "\n";
    }

    private static String line(double x1, double y1, double x2, double y2, String layer) {
        return "0\nLINE\n8\n" + layer + "\n10\n" + x1 + "\n20\n" + y1
                + "\n11\n" + x2 + "\n21\n" + y2 + "\n";
    }

    private static String text(double x, double y, String content, String layer) {
        return "0\nTEXT\n8\n" + layer + "\n10\n" + x + "\n20\n" + y
                + "\n40\n250\n1\n" + content + "\n";
    }

    /** 图纸空间布局块：VIEWPORT 的 12/22 是模型空间视图中心，45 是视图高度。 */
    private static String layoutBlock(String name, double cx, double cy) {
        return "0\nBLOCK\n8\n0\n2\n" + name + "\n70\n1\n10\n0\n20\n0\n30\n0\n3\n" + name + "\n1\n\n"
                + "0\nVIEWPORT\n8\n0\n10\n100\n20\n100\n40\n400\n41\n300\n"
                + "12\n" + cx + "\n22\n" + cy + "\n45\n3000\n"
                + "0\nENDBLK\n8\n0\n";
    }

    private static SheetSplitter.SplitResult parseAndSplit(byte[] bytes, String mode) {
        DxfParser.Result r = DxfParser.parse(bytes);
        return SheetSplitter.split(r.entities(), r.layouts(), mode);
    }

    private static long totalOf(SheetSplitter.SplitResult s) {
        return s.sheets().stream().mapToLong(SheetDef::size).sum();
    }

    @Test
    void autoDetectsThreePolylineFramesAndNamesThemFromTitleText() {
        String[] titles = {"一层弱电平面图", "二层安防系统图", "地下层桥架布置图"};
        StringBuilder b = new StringBuilder();
        for (int k = 0; k < 3; k++) {
            double x0 = k * 6000d;
            b.append(rect(x0, 0, x0 + 4000, 3000, "图框"));
            for (int j = 0; j < 6; j++) {
                b.append(line(x0 + 200 + j * 100, 300, x0 + 300 + j * 100, 800, "WALL"));
            }
            b.append(text(x0 + 2500, 300, titles[k], "TITLE"));
        }
        DxfParser.Result parsed = DxfParser.parse(dxf(b.toString()));
        SheetSplitter.SplitResult s = SheetSplitter.split(parsed.entities(), parsed.layouts(), "auto");

        assertEquals("frame", s.mode(), "应优先按图框拆分");
        assertEquals(3, s.sheets().size());
        assertEquals(parsed.entities().size(), totalOf(s), "所有图元都要有归属，不能丢");
        for (int i = 0; i < 3; i++) {
            assertEquals(8, s.sheets().get(i).size(), "每张 = 1 图框 + 6 线 + 1 标题");
            assertTrue(s.sheets().get(i).name().contains(titles[i]),
                    "第 " + (i + 1) + " 张应取到自己的图名，实际: " + s.sheets().get(i).name());
            assertNotNull(s.sheets().get(i).bbox());
            assertEquals("frame", s.sheets().get(i).source());
        }
    }

    @Test
    void fourLineFrameOnTitleLayerIsDetectedToo() {
        StringBuilder b = new StringBuilder();
        for (int k = 0; k < 2; k++) {
            double x0 = k * 5000d;
            double x1 = x0 + 4000;
            b.append(line(x0, 0, x1, 0, "TK-图框"));
            b.append(line(x0, 3000, x1, 3000, "TK-图框"));
            b.append(line(x0, 0, x0, 3000, "TK-图框"));
            b.append(line(x1, 0, x1, 3000, "TK-图框"));
            for (int j = 0; j < 10; j++) {
                b.append(line(x0 + 100 + j * 100, 200, x0 + 150 + j * 100, 900, "WALL"));
            }
            b.append(text(x0 + 2400, 250, "第" + (k + 1) + "张平面图", "TITLE"));
        }
        SheetSplitter.SplitResult s = parseAndSplit(dxf(b.toString()), "frame");

        assertEquals("frame", s.mode());
        assertEquals(2, s.sheets().size(), "4 条 LINE 拼成的图框也要能识别");
        assertEquals(30, totalOf(s), "2 × (4 图框线 + 10 墙线 + 1 标题)");
        assertTrue(s.sheets().get(0).name().contains("第1张平面图"));
        assertTrue(s.sheets().get(1).name().contains("第2张平面图"));
    }

    @Test
    void paperSpaceViewportsBecomeSeparateSheets() {
        String blocks = layoutBlock("*Paper_Space", 2000, 1500)
                + layoutBlock("*Paper_Space1", 10000, 1500);
        StringBuilder entities = new StringBuilder();
        for (int j = 0; j < 8; j++) {
            entities.append(line(100 + j * 200, 200, 250 + j * 200, 900, "WALL"));
            entities.append(line(8100 + j * 200, 200, 8250 + j * 200, 900, "WALL"));
        }
        DxfParser.Result parsed = DxfParser.parse(dxfWithBlocks(blocks, entities.toString()));

        assertEquals(2, parsed.layouts().size(), "应读到 2 个图纸空间布局");
        assertEquals(1, parsed.layouts().get(0).viewportRects().size());
        assertEquals(16, parsed.entities().size(), "VIEWPORT 不应作为 2D 图元输出");

        SheetSplitter.SplitResult s = SheetSplitter.split(parsed.entities(), parsed.layouts(), "auto");
        assertEquals("layout", s.mode(), "有 2 个带视口的布局时优先按布局拆分");
        assertEquals(2, s.sheets().size());
        for (SheetDef def : s.sheets()) {
            assertEquals(8, def.size(), "每个视口只应包含自己范围内的图元");
            assertEquals("layout", def.source());
        }
    }

    @Test
    void autoKeepsBlankGapDrawingAsOneSheet() {
        StringBuilder b = new StringBuilder();
        for (int g = 0; g < 3; g++) {
            for (int j = 0; j < 60; j++) {
                double x = g * 5000d + (j % 20) * 50;
                double y = (j * 15) % 1000;
                b.append(line(x, y, x + 30, y + 20, "WALL"));
            }
        }
        SheetSplitter.SplitResult auto = parseAndSplit(dxf(b.toString()), "auto");

        assertEquals("none", auto.mode(), "auto 不应把一张图里的空白分区当成多张图纸");
        assertEquals(1, auto.sheets().size());
        assertEquals(180, totalOf(auto));
    }

    @Test
    void blankGapsBetweenDrawingGroupsAreDetectedWhenNoFramesExist() {
        StringBuilder b = new StringBuilder();
        for (int g = 0; g < 3; g++) {
            for (int j = 0; j < 60; j++) {
                double x = g * 5000d + (j % 20) * 50;
                double y = (j * 15) % 1000;
                b.append(line(x, y, x + 30, y + 20, "WALL"));
            }
        }
        SheetSplitter.SplitResult s = parseAndSplit(dxf(b.toString()), "cluster");

        assertEquals("cluster", s.mode());
        assertEquals(3, s.sheets().size(), "手动选择空白间隔分区时，3 组横排图元应切成 3 张");
        assertEquals(180, totalOf(s));
        assertTrue(s.notice().contains("空白间隔"));
    }

    @Test
    void layerModeGroupsOverlappingGeometryByLayer() {
        StringBuilder b = new StringBuilder();
        for (int g = 0; g < 3; g++) {
            for (int j = 0; j < 30; j++) {
                double x = (j % 15) * 60;
                b.append(line(x, g * 100 + j, x + 40, g * 100 + j + 30, "LAYER_" + g));
            }
        }
        SheetSplitter.SplitResult s = parseAndSplit(dxf(b.toString()), "layer");

        assertEquals("layer", s.mode());
        assertEquals(3, s.sheets().size());
        assertEquals(90, totalOf(s));
        for (SheetDef def : s.sheets()) {
            assertEquals(30, def.size());
        }
        assertTrue(s.sheets().stream().anyMatch(d -> d.name().equals("LAYER_0")));
    }

    @Test
    void noneModeKeepsEverythingInOneSheet() {
        StringBuilder b = new StringBuilder();
        for (int j = 0; j < 40; j++) {
            b.append(line(j * 10, 0, j * 10 + 5, 100, "WALL"));
        }
        SheetSplitter.SplitResult s = parseAndSplit(dxf(b.toString()), "none");

        assertEquals("none", s.mode());
        assertEquals(1, s.sheets().size());
        assertEquals(40, s.sheets().get(0).size());
        assertEquals("all", s.sheets().get(0).id());
    }

    /** 回归：户型平面的外墙/家具闭合矩形不能被当成图框。 */
    @Test
    void apartmentFloorPlanIsNotMistakenForMultipleSheets() {
        DxfParser.Result parsed = DxfParser.parse(
                com.example.cad2model.demo.DemoDxfFactory.dxf().getBytes(StandardCharsets.UTF_8));
        SheetSplitter.SplitResult s = SheetSplitter.split(parsed.entities(), parsed.layouts(), "auto");
        assertEquals(1, s.sheets().size(), "单张户型图不应被误拆成多张");
        assertEquals(parsed.entities().size(), s.sheets().get(0).size());
    }

    @Test
    void normalSingleDrawingHasNoLayoutsAndFallsBackToOneSheet() {
        StringBuilder b = new StringBuilder();
        b.append(rect(0, 0, 4000, 3000, "图框"));
        for (int j = 0; j < 20; j++) {
            b.append(line(100 + j * 100, 200, 150 + j * 100, 800, "WALL"));
        }
        DxfParser.Result parsed = DxfParser.parse(dxf(b.toString()));
        assertTrue(parsed.layouts().isEmpty());
        SheetSplitter.SplitResult s = SheetSplitter.split(parsed.entities(), parsed.layouts(), "auto");
        assertEquals(1, s.sheets().size(), "单张图纸不应被误拆");
        assertEquals(parsed.entities().size(), s.sheets().get(0).size());
    }
}
