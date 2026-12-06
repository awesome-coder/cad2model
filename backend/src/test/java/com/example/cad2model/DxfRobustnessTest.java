package com.example.cad2model;

import com.example.cad2model.config.CadProperties;
import com.example.cad2model.demo.DemoDxfFactory;
import com.example.cad2model.dxf.DxfParseException;
import com.example.cad2model.dxf.DxfParser;
import com.example.cad2model.model.ParseResult;
import com.example.cad2model.service.CadService;
import com.example.cad2model.service.DwgConverter;
import com.example.cad2model.service.ExtrusionService;
import org.junit.jupiter.api.Test;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 覆盖真实 CAD 导出文件的各种「脏格式」以及大图纸保护。 */
class DxfRobustnessTest {

    private static final byte[] BASE = DemoDxfFactory.dxf().getBytes(StandardCharsets.UTF_8);
    private static final int BASE_ENTITIES = DxfParser.parse(BASE).entities().size();

    @Test
    void extraBlankLineDoesNotBreakGroupValuePairing() {
        // 旧版：开头多一个空行会让组码/值奇偶翻转，直接报「未找到 ENTITIES 段」
        byte[] broken = concat("\n".getBytes(StandardCharsets.UTF_8), BASE);
        DxfParser.Result r = DxfParser.parse(broken);
        assertEquals(BASE_ENTITIES, r.entities().size(), "空行不应导致图元丢失");
        assertTrue(r.warnings().stream().anyMatch(w -> w.contains("自动跳过")), "应提示已自动修复");
    }

    @Test
    void bomCommentAndCrlfAreAccepted() {
        byte[] crlf = new String(BASE, StandardCharsets.UTF_8).replace("\n", "\r\n")
                .getBytes(StandardCharsets.UTF_8);
        byte[] withBom = concat(new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF}, crlf);
        byte[] withComment = concat("999\nAutoCAD export\n".getBytes(StandardCharsets.UTF_8), withBom);
        assertEquals(BASE_ENTITIES, DxfParser.parse(withComment).entities().size());
    }

    @Test
    void crOnlyLineEndingsAreAccepted() {
        byte[] cr = new String(BASE, StandardCharsets.UTF_8).replace("\n", "\r")
                .getBytes(StandardCharsets.UTF_8);
        assertEquals(BASE_ENTITIES, DxfParser.parse(cr).entities().size());
    }

    @Test
    void leadingSpacesInGroupCodesAreAccepted() {
        String text = new String(BASE, StandardCharsets.UTF_8);
        StringBuilder sb = new StringBuilder();
        boolean codeLine = true;
        for (String line : text.split("\n", -1)) {
            if (codeLine && !line.isEmpty()) {
                sb.append("  ").append(line).append(" \n");
            } else {
                sb.append(line).append('\n');
            }
            codeLine = !codeLine;
        }
        assertEquals(BASE_ENTITIES, DxfParser.parse(sb.toString().getBytes(StandardCharsets.UTF_8)).entities().size());
    }

    @Test
    void nakedDxfWithoutSectionWrappersIsParsedAsModelSpace() {
        String text = "0\nLINE\n8\nWALL\n10\n0\n20\n0\n11\n100\n21\n50\n"
                + "0\nCIRCLE\n8\nWALL\n10\n50\n20\n50\n40\n25\n0\nEOF\n";
        DxfParser.Result r = DxfParser.parse(text.getBytes(StandardCharsets.UTF_8));
        assertEquals(2, r.entities().size(), "裸 DXF 也应解析出图元");
        assertTrue(r.warnings().stream().anyMatch(w -> w.contains("裸 DXF")));
    }

    @Test
    void gbkChineseLayerNameIsDecoded() {
        String text = new String(BASE, StandardCharsets.UTF_8).replace("\nWALL\n", "\n弱电平面\n");
        byte[] gbk = text.getBytes(Charset.forName("GBK"));
        DxfParser.Result r = DxfParser.parse(gbk);
        assertTrue(r.layerColors().containsKey("弱电平面"), "GBK 中文图层名不应乱码");
        assertTrue(r.entities().stream().anyMatch(e -> "弱电平面".equals(e.layer())));
    }

    @Test
    void binaryFormatsAreRejectedWithActionableMessage() {
        DxfParseException dwg = assertThrows(DxfParseException.class,
                () -> DxfParser.parse("AC1015\u0000\u0000binary data".getBytes(StandardCharsets.ISO_8859_1)));
        assertTrue(dwg.getMessage().contains("DWG"));

        DxfParseException binaryDxf = assertThrows(DxfParseException.class,
                () -> DxfParser.parse("AutoCAD Binary DXF\r\n\u001a\0 junk".getBytes(StandardCharsets.ISO_8859_1)));
        assertTrue(binaryDxf.getMessage().contains("二进制 DXF"));

        DxfParseException rar = assertThrows(DxfParseException.class,
                () -> DxfParser.parse("Rar!\u001a\u0007\0 archive".getBytes(StandardCharsets.ISO_8859_1)));
        assertTrue(rar.getMessage().contains("压缩包"));
    }

    @Test
    void largeFileIsParsedInOnePassWithoutBlowingUp() {
        int lines = 30_000;
        StringBuilder sb = new StringBuilder(lines * 60);
        sb.append("0\nSECTION\n2\nENTITIES\n");
        for (int i = 0; i < lines; i++) {
            sb.append("0\nLINE\n8\nBULK\n10\n").append(i).append("\n20\n0\n11\n")
                    .append(i + 1).append("\n21\n1\n");
        }
        sb.append("0\nENDSEC\n0\nEOF\n");
        byte[] big = sb.toString().getBytes(StandardCharsets.UTF_8);
        long t0 = System.nanoTime();
        DxfParser.Result r = DxfParser.parse(big);
        long ms = (System.nanoTime() - t0) / 1_000_000;
        assertEquals(lines, r.entities().size());
        assertTrue(ms < 8000, "30k 图元解析应在数秒内完成，实际 " + ms + "ms");
    }

    @Test
    void uploadLimitIs256MbAndPreviewIsSampledButMeshUsesFullData() {
        assertEquals(256L * 1024 * 1024, new CadProperties().getMaxUploadBytes());

        CadProperties props = new CadProperties();
        props.setMaxPreviewEntities(100);
        props.setMaxTriangles(5000);
        CadService service = new CadService(props, new ExtrusionService(), new DwgConverter(props));

        StringBuilder sb = new StringBuilder();
        sb.append("0\nSECTION\n2\nENTITIES\n");
        for (int i = 0; i < 1000; i++) {
            sb.append("0\nLINE\n8\nWALL\n10\n").append(i).append("\n20\n0\n11\n")
                    .append(i + 1).append("\n21\n1\n");
        }
        sb.append("0\nENDSEC\n0\nEOF\n");
        ParseResult result = service.parse(sb.toString().getBytes(StandardCharsets.UTF_8), "bulk.dxf");

        assertEquals(1000, result.totalEntities(), "服务端保留完整图元数");
        assertEquals(100, result.entities().size(), "前端预览只返回抽样图元");
        assertTrue(result.warnings().stream().anyMatch(w -> w.contains("抽样")));
        assertFalse(result.bbox() == null);
        var mesh = service.mesh(result.jobId(), null);
        assertTrue(mesh.triangleCount() > 3000,
                "三维建模应使用完整的 1000 条图元，抽稀后的 100 条只会生成约 1200 面");
        assertEquals(Boolean.TRUE, mesh.stats().get("truncated"), "应触发三角面上限保护");
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] out = new byte[a.length + b.length];
        System.arraycopy(a, 0, out, 0, a.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }
}
