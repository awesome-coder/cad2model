package com.example.cad2model;

import com.example.cad2model.config.CadProperties;
import com.example.cad2model.demo.DemoDxfFactory;
import com.example.cad2model.dxf.DxfParser;
import com.example.cad2model.export.GlbExporter;
import com.example.cad2model.export.ObjExporter;
import com.example.cad2model.export.SvgExporter;
import com.example.cad2model.model.EntityDto;
import com.example.cad2model.model.MeshPayload;
import com.example.cad2model.model.MeshRequest;
import com.example.cad2model.model.ParseResult;
import com.example.cad2model.service.CadService;
import com.example.cad2model.service.DwgConverter;
import com.example.cad2model.service.ExtrusionService;
import com.example.cad2model.service.MeshBuilder;
import com.example.cad2model.service.RegionFilter;
import com.example.cad2model.web.ApiException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CadPipelineTest {

    private final byte[] dxf = DemoDxfFactory.dxf().getBytes(StandardCharsets.UTF_8);

    @Test
    void parserReadsEntitiesLayersBlocksAndUnits() {
        DxfParser.Result result = DxfParser.parse(dxf);

        assertFalse(result.entities().isEmpty(), "应解析出图元");
        assertEquals(1.0, result.unitToMm(), 1e-9);
        assertEquals("mm", result.unitName());
        assertTrue(result.layerColors().containsKey("WALL"));
        assertTrue(result.counts().getOrDefault("POLYLINE", 0) >= 5);
        // 门由块引用展开（DOOR_900 块内是 LINE + ARC；NanoDXF 已把 ARC 离散成 POLYLINE）
        assertTrue(result.entities().stream().anyMatch(e -> "DOOR".equals(e.layer())),
                "INSERT 应被展开为具体图元");
        assertEquals(1, result.blockCount());
    }

    @Test
    void extrusionProducesMeshWithExpectedHeight() {
        DxfParser.Result parsed = DxfParser.parse(dxf);
        MeshPayload mesh = new ExtrusionService().build(parsed.entities(),
                new MeshRequest(3000d, 240d, 0d, 48, null), 1.0, 48);

        assertTrue(mesh.triangleCount() > 100, "应生成足量三角面");
        assertEquals(mesh.vertexCount(), mesh.indices().length, "当前实现顶点与索引 1:1");
        for (int index : mesh.indices()) {
            assertTrue(index >= 0 && index < mesh.vertexCount(), "索引必须落在顶点范围内: " + index);
        }
        assertNotNull(mesh.bbox());
        assertEquals(0.0, mesh.bbox()[2], 1e-6, "底面标高为 0");
        assertEquals(3000.0, mesh.bbox()[5], 1e-6, "顶面标高为 3000mm");
        assertTrue(mesh.bbox()[3] - mesh.bbox()[0] > 9000, "X 方向跨度应覆盖外墙");
    }

    @Test
    void layerFilterLimitsGeometry() {
        DxfParser.Result parsed = DxfParser.parse(dxf);
        MeshPayload all = new ExtrusionService().build(parsed.entities(),
                new MeshRequest(3000d, 240d, 0d, 48, null), 1.0, 48);
        MeshPayload wallsOnly = new ExtrusionService().build(parsed.entities(),
                new MeshRequest(3000d, 240d, 0d, 48, List.of("WALL")), 1.0, 48);

        assertTrue(wallsOnly.triangleCount() > 0);
        assertTrue(wallsOnly.triangleCount() < all.triangleCount());
    }

    @Test
    void exportersProduceValidHeaders() {
        DxfParser.Result parsed = DxfParser.parse(dxf);
        MeshPayload mesh = new ExtrusionService().build(parsed.entities(),
                new MeshRequest(3000d, 240d, 0d, 48, null), 1.0, 48);

        byte[] obj = ObjExporter.export(mesh, "demo");
        String objText = new String(obj, StandardCharsets.UTF_8);
        assertTrue(objText.startsWith("# exported by cad2model"));
        assertTrue(objText.contains("\nf "));

        byte[] glb = GlbExporter.export(mesh);
        ByteBuffer buffer = ByteBuffer.wrap(glb).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(0x46546C67, buffer.getInt(), "GLB magic");
        assertEquals(2, buffer.getInt(), "glTF 版本");
        assertEquals(glb.length, buffer.getInt(), "GLB 总长度必须与实际字节数一致");

        ParseResult forSvg = new ParseResult("job", "demo.dxf", "DXF", "mm", 1.0, List.of(),
                parsed.entities(), new double[]{0, 0, 9000, 7000}, parsed.counts(), List.of(), 1, dxf.length);
        String svg = new String(SvgExporter.export(forSvg), StandardCharsets.UTF_8);
        assertTrue(svg.contains("<svg"));
        assertTrue(svg.contains("<polyline") || svg.contains("<polygon"));

        java.util.regex.Matcher defaultSize = java.util.regex.Pattern
                .compile("width=\"(\\d+)\" height=\"(\\d+)\"").matcher(svg);
        assertTrue(defaultSize.find(), "SVG 应带 width/height");
        assertTrue(Integer.parseInt(defaultSize.group(1)) <= 1920, "默认 SVG 宽度不应超过 1920");
        assertTrue(Integer.parseInt(defaultSize.group(2)) <= 1080, "默认 SVG 高度不应超过 1080");

        String smallSvg = new String(SvgExporter.export(forSvg, 800, 600), StandardCharsets.UTF_8);
        java.util.regex.Matcher size = java.util.regex.Pattern
                .compile("width=\"(\\d+)\" height=\"(\\d+)\"").matcher(smallSvg);
        assertTrue(size.find(), "SVG 应带 width/height");
        assertTrue(Integer.parseInt(size.group(1)) <= 800, "导出宽度不能超过屏幕宽度");
        assertTrue(Integer.parseInt(size.group(2)) <= 600, "导出高度不能超过屏幕高度");
    }

    @Test
    void blockBasePointIsAppliedOnInsert() {
        String block = "0\nBLOCK\n8\n0\n2\nB1\n70\n0\n10\n10.0\n20\n10.0\n30\n0.0\n3\nB1\n1\n\n"
                + "0\nLINE\n8\n0\n10\n10.0\n20\n10.0\n30\n0.0\n11\n20.0\n21\n20.0\n31\n0.0\n"
                + "0\nENDBLK\n";
        String insert = "0\nINSERT\n8\n0\n2\nB1\n10\n100.0\n20\n100.0\n30\n0.0\n";
        byte[] data = ("0\nSECTION\n2\nBLOCKS\n" + block + "0\nENDSEC\n"
                + "0\nSECTION\n2\nENTITIES\n" + insert + "0\nENDSEC\n0\nEOF\n")
                .getBytes(StandardCharsets.UTF_8);

        DxfParser.Result parsed = DxfParser.parse(data);

        assertEquals(1, parsed.entities().size());
        List<double[]> pts = parsed.entities().get(0).points();
        assertEquals(100.0, pts.get(0)[0], 1e-6, "块基点 (10,10) 应先归零再叠加插入点 100");
        assertEquals(100.0, pts.get(0)[1], 1e-6);
        assertEquals(110.0, pts.get(1)[0], 1e-6);
        assertEquals(110.0, pts.get(1)[1], 1e-6);
    }

    @Test
    void multiStoreyStacksFloorsAndCutsOpenings() {
        DxfParser.Result parsed = DxfParser.parse(dxf);
        MeshPayload single = new ExtrusionService().build(parsed.entities(),
                new MeshRequest(3000d, 240d, 0d, 48, null, null, null, 1, 200d), 1.0, 48);
        MeshPayload stacked = new ExtrusionService().build(parsed.entities(),
                new MeshRequest(3000d, 240d, 0d, 48, null, null, null, 3, 200d), 1.0, 48);

        assertEquals(1, ((Number) single.stats().get("floors")).intValue());
        assertEquals(3, ((Number) stacked.stats().get("floors")).intValue());
        assertEquals(3, ((Number) stacked.stats().get("slabs")).intValue(), "每层一块楼板");
        assertEquals(9000.0, stacked.bbox()[5], 1e-6, "三层应堆叠到 9000mm");
        assertTrue(stacked.triangleCount() > single.triangleCount());
        assertTrue(((Number) single.stats().get("openings")).intValue() >= 3, "应识别出门窗洞口");
        assertTrue(hasColor(single, MeshBuilder.COLOR_GLASS), "窗洞应生成玻璃");
        assertTrue(hasColor(single, MeshBuilder.COLOR_DOOR), "门洞应生成门板");
    }

    @Test
    void openingsHaveRealWorldDimensions() {
        DxfParser.Result parsed = DxfParser.parse(dxf);
        MeshPayload mesh = new ExtrusionService().build(parsed.entities(),
                new MeshRequest(3000d, 240d, 0d, 48, null), 1.0, 48);

        assertEquals(1500.0, maxZSpan(mesh, MeshBuilder.COLOR_GLASS), 1e-6,
                "窗洞高度应为 2400-900=1500mm");
        assertEquals(2100.0, maxZSpan(mesh, MeshBuilder.COLOR_DOOR), 1e-6,
                "门洞高度应为 2100mm");
    }

    private static double maxZSpan(MeshPayload mesh, float[] color) {
        double max = 0;
        for (int t = 0; t < mesh.triangleCount(); t++) {
            int v = t * 3;
            if (Math.abs(mesh.colors()[v * 3] - color[0]) > 1e-4) {
                continue;
            }
            double minZ = Double.MAX_VALUE;
            double maxZ = -Double.MAX_VALUE;
            for (int k = 0; k < 3; k++) {
                double z = mesh.positions()[(v + k) * 3 + 2];
                minZ = Math.min(minZ, z);
                maxZ = Math.max(maxZ, z);
            }
            max = Math.max(max, maxZ - minZ);
        }
        return max;
    }

    private static boolean hasColor(MeshPayload mesh, float[] color) {
        for (int i = 0; i + 2 < mesh.colors().length; i += 3) {
            if (Math.abs(mesh.colors()[i] - color[0]) < 1e-4
                    && Math.abs(mesh.colors()[i + 1] - color[1]) < 1e-4
                    && Math.abs(mesh.colors()[i + 2] - color[2]) < 1e-4) {
                return true;
            }
        }
        return false;
    }

    @Test
    void regionClipTrimsLinesAndPolygons() {
        EntityDto inside = EntityDto.line(new double[]{100, 100}, new double[]{200, 200}, "WALL", "#fff");
        // 一端落在选区内、一端在选区外：裁剪到区域边界
        EntityDto crossing = EntityDto.line(new double[]{300, 300}, new double[]{900, 300}, "WALL", "#fff");
        EntityDto outside = EntityDto.line(new double[]{800, 800}, new double[]{900, 900}, "WALL", "#fff");
        double[] region = RegionFilter.normalize(List.of(0d, 0d, 500d, 500d));

        List<EntityDto> clipped = RegionFilter.clip(List.of(inside, crossing, outside), region);

        assertEquals(2, clipped.size());
        assertEquals("LINE", clipped.get(0).type());
        assertEquals(100d, clipped.get(0).points().get(0)[0], 1e-6);
        assertEquals(200d, clipped.get(0).points().get(1)[1], 1e-6);
        EntityDto trimmed = clipped.get(1);
        assertEquals(300d, trimmed.points().get(0)[0], 1e-6);
        assertEquals(500d, trimmed.points().get(1)[0], 1e-6);
        assertEquals(300d, trimmed.points().get(1)[1], 1e-6);
        assertNull(RegionFilter.normalize(null));
        assertNull(RegionFilter.normalize(List.of()));
    }

    @Test
    void regionClipKeepsClosedPolygonClosed() {
        EntityDto square = EntityDto.polyline(List.of(
                new double[]{0, 0}, new double[]{100, 0}, new double[]{100, 100}, new double[]{0, 100}),
                true, "WALL", "#fff");
        double[] region = RegionFilter.normalize(List.of(0d, 0d, 50d, 50d));

        List<EntityDto> clipped = RegionFilter.clip(List.of(square), region);

        assertEquals(1, clipped.size());
        EntityDto out = clipped.get(0);
        assertTrue(out.closed(), "裁剪后仍应为闭合多边形，才能按体块拉伸");
        assertEquals(4, out.points().size());
        for (double[] p : out.points()) {
            assertTrue(p[0] >= -1e-6 && p[0] <= 50 + 1e-6 && p[1] >= -1e-6 && p[1] <= 50 + 1e-6,
                    "裁剪结果不能超出选区");
        }
    }

    @Test
    void regionValidationRejectsBadBounds() {
        ApiException size = assertThrows(ApiException.class,
                () -> RegionFilter.normalize(List.of(0d, 0d, 100d)));
        assertEquals(HttpStatus.BAD_REQUEST, size.getStatus());

        ApiException zeroArea = assertThrows(ApiException.class,
                () -> RegionFilter.normalize(List.of(100d, 100d, 100d, 200d)));
        assertEquals(HttpStatus.BAD_REQUEST, zeroArea.getStatus());
    }

    @Test
    void meshOnlyExtrudesSelectedRegion() {
        CadProperties properties = new CadProperties();
        CadService service = new CadService(properties, new ExtrusionService(), new DwgConverter(properties));
        ParseResult parsed = service.parseDemo();
        MeshPayload all = service.mesh(parsed.jobId(),
                new MeshRequest(3000d, 240d, 0d, 48, null));
        // 示例图纸范围 0..9000 x 0..7000，只取左半边
        MeshPayload half = service.mesh(parsed.jobId(),
                new MeshRequest(3000d, 240d, 0d, 48, null, null,
                        List.of(-100d, -100d, 4500d, 7100d)));

        assertTrue(half.triangleCount() > 0, "选区内应生成网格");
        assertTrue(half.triangleCount() < all.triangleCount(), "选区建模的三角面应少于整图");
        assertNotNull(half.bbox());
        assertTrue(half.bbox()[3] < all.bbox()[3], "三维包围盒应被裁剪到选区附近，而不是整图宽度");
        assertNotNull(half.stats().get("regionEntities"));
        assertEquals(parsed.totalEntities(),
                ((Number) half.stats().get("sourceEntities")).longValue());
        assertEquals(3000.0, half.bbox()[5], 1e-6);
    }

    @Test
    void emptyRegionIsRejected() {
        CadProperties properties = new CadProperties();
        CadService service = new CadService(properties, new ExtrusionService(), new DwgConverter(properties));
        ParseResult parsed = service.parseDemo();

        ApiException ex = assertThrows(ApiException.class, () -> service.mesh(parsed.jobId(),
                new MeshRequest(3000d, 240d, 0d, 48, null, null,
                        List.of(100_000d, 100_000d, 101_000d, 101_000d))));
        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, ex.getStatus());
    }
}
