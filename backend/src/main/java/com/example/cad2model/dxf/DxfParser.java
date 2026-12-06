package com.example.cad2model.dxf;

import com.example.cad2model.model.EntityDto;
import com.example.cad2model.model.LayoutInfo;
import com.nanodxf.CADParser;
import com.nanodxf.ParseConfig;
import com.nanodxf.ParseError;
import com.nanodxf.ParseResult;
import com.nanodxf.entity.CADEntity;
import com.nanodxf.layer.CADLayer;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryCollection;
import org.locationtech.jts.geom.LineString;
import org.locationtech.jts.geom.Point;
import org.locationtech.jts.geom.Polygon;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * DXF 解析入口：使用 NanoDXF 完成组码读取、编码检测、OCS/WCS 变换、INSERT 递归展开与容错，
 * 再转换成前端/三维模块共用的 {@link EntityDto}。
 *
 * <p>NanoDXF 已经把 ARC/CIRCLE/ELLIPSE/SPLINE 离散成 JTS 几何，因此这里统一输出 POLYLINE；
 * 闭合轮廓（LinearRing/Polygon）保持 closed=true，开放线保持 closed=false。</p>
 *
 * <p>布局视口需要扫描 BLOCKS 段，交给轻量的 {@link LegacyDxfParser#parseLayouts(byte[])}；
 * 为避免 100MB+ 文件重复扫描，只对 32MB 以内的图纸做布局识别，大图纸按整图处理。</p>
 */
public final class DxfParser {

    private static final String DEFAULT_COLOR = "#c9d1d9";
    private static final long LAYOUT_SCAN_MAX_BYTES = 32L * 1024L * 1024L;

    public record Result(
            List<EntityDto> entities,
            Map<String, String> layerColors,
            Set<String> frozenLayers,
            Map<String, Integer> counts,
            List<String> warnings,
            double unitToMm,
            String unitName,
            int blockCount,
            /** 从 BLOCKS 段的 *Paper_Space* 块推断出的布局及其模型空间视口范围。 */
            List<LayoutInfo> layouts
    ) {
    }

    private DxfParser() {
    }

    public static Result parse(byte[] data) {
        if (data == null || data.length == 0) {
            throw new DxfParseException("文件为空");
        }
        checkMagic(data);
        Sanitized sanitized = sanitize(data);
        Path temp = null;
        try {
            temp = Files.createTempFile("cad2model-", ".dxf");
            Files.write(temp, sanitized.bytes());
            ParseConfig config = ParseConfig.builder()
                    // 保持图纸原始单位，由 unitToMm 统一换算，避免 NanoDXF 把 mm 图缩成米
                    .applyUnitConversion(false)
                    .arcTolerance(1.0)
                    .build();
            ParseResult nano = new CADParser(config).parse(temp);
            return convert(sanitized.bytes(), nano, sanitized.notes());
        } catch (IOException ex) {
            throw new DxfParseException("DXF 读取失败: " + ex.getMessage(), ex);
        } catch (RuntimeException ex) {
            throw new DxfParseException("DXF 解析失败: " + ex.getMessage(), ex);
        } finally {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException ignored) {
                    // 临时文件清理失败不影响结果
                }
            }
        }
    }

    // ---------------------------------------------------------------- 转换

    private static Result convert(byte[] data, ParseResult nano, List<String> notes) {
        Map<String, String> layerColors = new LinkedHashMap<>();
        Set<String> frozenLayers = new HashSet<>();
        for (CADLayer layer : nano.getLayers().values()) {
            layerColors.put(layer.getName(), rgb(layer.colorRgb()));
            if (!layer.isVisible()) {
                frozenLayers.add(layer.getName());
            }
        }
        // NanoDXF 只读取 70 的冻结位；DXF 里 62 为负数表示图层关闭，同样默认不显示
        frozenLayers.addAll(scanOffLayers(data));

        List<EntityDto> entities = new ArrayList<>();
        Map<String, Integer> counts = new TreeMap<>();
        Set<String> skippedTypes = new LinkedHashSet<>();
        int unresolvedInserts = 0;

        for (CADEntity entity : nano.getEntities()) {
            String type = entity.getType() == null ? "" : entity.getType().toUpperCase(Locale.ROOT);
            String layer = entity.getLayer() == null || entity.getLayer().isBlank()
                    ? "0" : entity.getLayer();
            String color = entityColor(entity, layer, layerColors);
            Geometry geometry = entity.geometry();
            if (geometry == null || geometry.isEmpty()) {
                continue;
            }
            switch (type) {
                case "INSERT" -> unresolvedInserts++;
                case "ATTDEF", "ATTRIB", "DIMENSION", "LEADER", "MULTILEADER",
                        "VIEWPORT", "HATCH", "BLOCK", "ENDBLK", "SEQEND" -> skippedTypes.add(type);
                case "TEXT", "MTEXT" -> {
                    EntityDto dto = textEntity(entity, layer, color);
                    if (dto != null) {
                        entities.add(dto);
                        counts.merge(dto.type(), 1, Integer::sum);
                    }
                }
                case "POINT" -> {
                    if (geometry instanceof Point point) {
                        entities.add(EntityDto.point(xy(point.getCoordinate()), layer, color));
                        counts.merge("POINT", 1, Integer::sum);
                    }
                }
                case "SOLID", "3DFACE", "FACE3D" -> {
                    List<double[]> face = facePoints(geometry);
                    if (face.size() >= 3) {
                        entities.add(EntityDto.face3d(face, layer, color));
                        counts.merge("FACE3D", 1, Integer::sum);
                    }
                }
                default -> {
                    int before = entities.size();
                    addCurveEntities(geometry, layer, color, entities, counts);
                    if (entities.size() == before) {
                        skippedTypes.add(type);
                    }
                }
            }
        }

        // 布局视口：小图纸才扫 BLOCKS，避免 128MB 级图纸解析两次
        List<LayoutInfo> layouts = scanLayouts(data);

        List<String> warnings = new ArrayList<>(notes);
        if (nano.getErrors() != null) {
            int shown = 0;
            for (ParseError error : nano.getErrors()) {
                if (shown >= 20) {
                    break;
                }
                String message = error.getMessage();
                if (message != null && !message.isBlank()) {
                    warnings.add("nano-dxf: " + message);
                    shown++;
                }
            }
        }
        if (unresolvedInserts > 0) {
            warnings.add("有 " + unresolvedInserts + " 个块引用未能展开，已跳过");
        }
        if (!skippedTypes.isEmpty()) {
            warnings.add("已跳过实体类型: " + String.join(", ", skippedTypes));
        }

        Unit unit = unit(nano.getMetadata() == null ? 0 : nano.getMetadata().getInsunits());
        return new Result(
                List.copyOf(entities),
                Map.copyOf(layerColors),
                Set.copyOf(frozenLayers),
                Map.copyOf(counts),
                List.copyOf(warnings),
                unit.factor,
                unit.name,
                countBlocks(data),
                List.copyOf(layouts));
    }

    private static EntityDto textEntity(CADEntity entity, String layer, String color) {
        Geometry geometry = entity.geometry();
        if (!(geometry instanceof Point point)) {
            return null;
        }
        Object text = entity.getProperties().get("text");
        if (text == null || text.toString().isBlank()) {
            return null;
        }
        Object height = entity.getProperties().get("height");
        Object rotation = entity.getProperties().get("rotation");
        return EntityDto.text(xy(point.getCoordinate()), text.toString(),
                height instanceof Number n ? Math.abs(n.doubleValue()) : 2.5,
                rotation instanceof Number n ? n.doubleValue() : 0,
                layer, color);
    }

    private static void addCurveEntities(Geometry geometry, String layer, String color,
                                         List<EntityDto> out, Map<String, Integer> counts) {
        if (geometry instanceof GeometryCollection collection && !(geometry instanceof Polygon)) {
            for (int i = 0; i < collection.getNumGeometries(); i++) {
                addCurveEntities(collection.getGeometryN(i), layer, color, out, counts);
            }
            return;
        }
        if (geometry instanceof Polygon polygon) {
            addLine(polygon.getExteriorRing().getCoordinates(), true, layer, color, out, counts);
            return;
        }
        if (geometry instanceof LineString line) {
            addLine(line.getCoordinates(), line.isClosed(), layer, color, out, counts);
        }
    }

    private static void addLine(Coordinate[] coords, boolean closed, String layer, String color,
                                List<EntityDto> out, Map<String, Integer> counts) {
        List<double[]> pts = dedupe(coords);
        if (closed && pts.size() > 2 && same(pts.get(0), pts.get(pts.size() - 1))) {
            pts.remove(pts.size() - 1);
        }
        if (pts.size() < 2) {
            return;
        }
        if (pts.size() == 2 && !closed) {
            out.add(EntityDto.line(pts.get(0), pts.get(1), layer, color));
            counts.merge("LINE", 1, Integer::sum);
        } else {
            out.add(EntityDto.polyline(pts, closed, layer, color));
            counts.merge("POLYLINE", 1, Integer::sum);
        }
    }

    private static List<double[]> facePoints(Geometry geometry) {
        Coordinate[] coords;
        if (geometry instanceof Polygon polygon) {
            coords = polygon.getExteriorRing().getCoordinates();
        } else if (geometry instanceof LineString line) {
            coords = line.getCoordinates();
        } else {
            return List.of();
        }
        List<double[]> out = new ArrayList<>();
        for (Coordinate c : coords) {
            if (!out.isEmpty() && same(out.get(out.size() - 1), new double[]{c.getX(), c.getY()})) {
                continue;
            }
            out.add(new double[]{c.getX(), c.getY(), c.getZ()});
        }
        if (out.size() > 1 && same(out.get(0), out.get(out.size() - 1))) {
            out.remove(out.size() - 1);
        }
        return out.size() >= 3 && out.size() <= 4 ? out : List.of();
    }

    private static List<double[]> dedupe(Coordinate[] coords) {
        List<double[]> out = new ArrayList<>(coords.length);
        for (Coordinate c : coords) {
            double[] p = {c.getX(), c.getY()};
            if (out.isEmpty() || !same(out.get(out.size() - 1), p)) {
                out.add(p);
            }
        }
        return out;
    }

    private static boolean same(double[] a, double[] b) {
        return Math.abs(a[0] - b[0]) < 1e-9 && Math.abs(a[1] - b[1]) < 1e-9;
    }

    private static double[] xy(Coordinate c) {
        return new double[]{c.getX(), c.getY()};
    }

    private static String entityColor(CADEntity entity, String layer, Map<String, String> layerColors) {
        Object rgb = entity.getProperties().get("colorRgb");
        if (rgb instanceof int[] value && value.length >= 3) {
            return rgb(value);
        }
        return layerColors.getOrDefault(layer, DEFAULT_COLOR);
    }

    private static String rgb(int[] value) {
        if (value == null || value.length < 3) {
            return DEFAULT_COLOR;
        }
        return String.format("#%02x%02x%02x", clamp(value[0]), clamp(value[1]), clamp(value[2]));
    }

    private static int clamp(int v) {
        return Math.max(0, Math.min(255, v));
    }

    // ---------------------------------------------------------------- 单位与辅助

    private record Unit(double factor, String name) {
    }

    private static Unit unit(int insunits) {
        return switch (insunits) {
            case 1 -> new Unit(25.4, "in");
            case 2 -> new Unit(304.8, "ft");
            case 5 -> new Unit(10.0, "cm");
            case 6 -> new Unit(1000.0, "m");
            default -> new Unit(1.0, "mm");
        };
    }

    /** 统计 BLOCKS 段里的 BLOCK 记录数量（用于界面统计）。 */
    private static int countBlocks(byte[] data) {
        int count = 0;
        boolean previousZero = false;
        int i = 0;
        while (i < data.length) {
            int start = i;
            while (i < data.length && data[i] != '\n') {
                i++;
            }
            int end = i;
            if (i < data.length) {
                i++;
            }
            if (end > start && data[end - 1] == '\r') {
                end--;
            }
            int a = start;
            int b = end;
            while (a < b && (data[a] == ' ' || data[a] == '\t')) {
                a++;
            }
            while (b > a && (data[b - 1] == ' ' || data[b - 1] == '\t')) {
                b--;
            }
            if (b - a == 1 && data[a] == '0') {
                previousZero = true;
                continue;
            }
            if (previousZero && b - a == 5
                    && (data[a] == 'B' || data[a] == 'b')
                    && (data[a + 1] == 'L' || data[a + 1] == 'l')
                    && (data[a + 2] == 'O' || data[a + 2] == 'o')
                    && (data[a + 3] == 'C' || data[a + 3] == 'c')
                    && (data[a + 4] == 'K' || data[a + 4] == 'k')) {
                count++;
            }
            previousZero = false;
        }
        return count;
    }

    private record Sanitized(byte[] bytes, List<String> notes) {
    }

    /**
     * 清理文件头：去掉 UTF-8 BOM 和开头的空行；没有 SECTION 包裹的裸 DXF 补一层模型空间 SECTION。
     * 这些是 CAD 查看器能容错、但 NanoDXF 会直接读不到实体的边界情况。
     */
    private static Sanitized sanitize(byte[] data) {
        List<String> notes = new ArrayList<>();
        int start = 0;
        if (data.length >= 3 && (data[0] & 0xff) == 0xEF && (data[1] & 0xff) == 0xBB
                && (data[2] & 0xff) == 0xBF) {
            start = 3;
        }
        int i = start;
        while (i < data.length) {
            int j = i;
            while (j < data.length && data[j] != '\n' && data[j] != '\r') {
                j++;
            }
            boolean blank = true;
            for (int k = i; k < j; k++) {
                if (data[k] != ' ' && data[k] != '\t') {
                    blank = false;
                    break;
                }
            }
            if (!blank) {
                break;
            }
            i = j;
            if (i < data.length && data[i] == '\r' && i + 1 < data.length && data[i + 1] == '\n') {
                i++;
            }
            if (i < data.length) {
                i++;
            }
            notes.add("已自动跳过文件开头的空行");
        }
        byte[] body = i > start ? java.util.Arrays.copyOfRange(data, i, data.length) : data;
        String head = new String(body, 0, Math.min(body.length, 8192),
                java.nio.charset.StandardCharsets.ISO_8859_1).toUpperCase(Locale.ROOT);
        if (!head.contains("SECTION")) {
            byte[] prefix = "0\nSECTION\n2\nENTITIES\n".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
            byte[] suffix = "0\nENDSEC\n0\nEOF\n".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
            byte[] wrapped = new byte[prefix.length + body.length + suffix.length];
            System.arraycopy(prefix, 0, wrapped, 0, prefix.length);
            System.arraycopy(body, 0, wrapped, prefix.length, body.length);
            System.arraycopy(suffix, 0, wrapped, prefix.length + body.length, suffix.length);
            body = wrapped;
            notes.add("裸 DXF（无 SECTION 包裹），已按模型空间解析");
        }
        return new Sanitized(body, List.copyOf(notes));
    }


    private static void checkMagic(byte[] data) {
        int n = Math.min(data.length, 40);
        String head = new String(data, 0, n, java.nio.charset.StandardCharsets.ISO_8859_1);
        if (head.startsWith("AutoCAD Binary DXF")) {
            throw new DxfParseException("这是二进制 DXF，请在 CAD 中另存为 ASCII DXF（R12 / R2000 / R2018）后重试");
        }
        if (head.startsWith("AC10") || head.startsWith("ACAD")) {
            throw new DxfParseException("这是 DWG 二进制文件，请另存为 ASCII DXF，或配置 cad.dwg.command 外部转换器");
        }
        if (head.startsWith("Rar!") || head.startsWith("PK\u0003\u0004") || head.startsWith("%PDF")) {
            throw new DxfParseException("上传的是压缩包 / PDF，请解压或在 CAD 中导出 ASCII DXF");
        }
        int printable = 0;
        for (int i = 0; i < n; i++) {
            int b = data[i] & 0xff;
            if (b == '\n' || b == '\r' || b == '\t' || (b >= 32 && b < 127) || b >= 128) {
                printable++;
            }
        }
        if (n > 0 && printable < n * 0.6) {
            throw new DxfParseException("文件不是可读的 DXF 文本（疑似二进制文件），请在 CAD 中另存为 ASCII DXF");
        }
    }

    /**
     * 轻量扫描 BLOCKS 段的 *Paper_Space* 块和 VIEWPORT，供「按布局拆分」使用。
     * 只读组码 12/22/45/40/41，不构造实体；32MB 以上的图纸跳过，避免重复扫描大文件。
     */
    private static List<LayoutInfo> scanLayouts(byte[] data) {
        if (data.length > LAYOUT_SCAN_MAX_BYTES) {
            return List.of();
        }
        List<LayoutInfo> out = new ArrayList<>();
        int[] pos = {0};
        String section = "";
        String blockName = null;
        List<double[]> rects = null;
        boolean expectSection = false;
        boolean inBlockHeader = false;
        boolean inViewport = false;
        double cx = 0;
        double cy = 0;
        double viewHeight = 0;
        double paperWidth = 0;
        double paperHeight = 0;
        while (true) {
            String codeLine = nextLine(data, pos);
            if (codeLine == null) {
                break;
            }
            String code = codeLine.trim();
            if (code.isEmpty()) {
                continue;
            }
            String value = nextLine(data, pos);
            if (value == null) {
                break;
            }
            String v = value.trim();
            if (expectSection) {
                section = v.toUpperCase(Locale.ROOT);
                expectSection = false;
                continue;
            }
            if (inBlockHeader) {
                if ("2".equals(code)) {
                    blockName = v;
                    inBlockHeader = false;
                    if (blockName.toUpperCase(Locale.ROOT).startsWith("*PAPER_SPACE")) {
                        rects = new ArrayList<>();
                    }
                }
                continue;
            }            if ("0".equals(code)) {
                if (inViewport) {
                    addViewport(rects, cx, cy, viewHeight, paperWidth, paperHeight);
                    inViewport = false;
                }
                String type = v.toUpperCase(Locale.ROOT);
                switch (type) {
                    case "SECTION" -> expectSection = true;
                    case "ENDSEC" -> {
                        if ("BLOCKS".equalsIgnoreCase(section)) {
                            return List.copyOf(out);
                        }
                    }
                    case "BLOCK" -> {
                        blockName = null;
                        rects = null;
                        inBlockHeader = true;
                    }
                    case "ENDBLK" -> {
                        if (blockName != null && rects != null
                                && blockName.toUpperCase(Locale.ROOT).startsWith("*PAPER_SPACE")) {
                            out.add(new LayoutInfo("布局 " + String.format(Locale.ROOT, "%02d", out.size() + 1),
                                    blockName, List.copyOf(rects)));
                        }
                        blockName = null;
                        rects = null;
                    }
                    case "VIEWPORT" -> {
                        if (rects != null) {
                            inViewport = true;
                            cx = cy = viewHeight = paperWidth = paperHeight = 0;
                        }
                    }
                    default -> {
                    }
                }
                continue;
            }
            if (inViewport) {
                switch (code) {
                    case "12" -> cx = number(v);
                    case "22" -> cy = number(v);
                    case "45" -> viewHeight = number(v);
                    case "40" -> paperWidth = number(v);
                    case "41" -> paperHeight = number(v);
                    default -> {
                    }
                }
            }
        }
        return List.copyOf(out);
    }

    /** 扫描 LAYER 表中 62 为负数的图层（图层关闭），与 70 的冻结位一起作为默认隐藏层。 */
    private static Set<String> scanOffLayers(byte[] data) {
        Set<String> off = new HashSet<>();
        int[] pos = {0};
        boolean inLayer = false;
        String name = null;
        Integer color = null;
        while (true) {
            String codeLine = nextLine(data, pos);
            if (codeLine == null) {
                break;
            }
            String code = codeLine.trim();
            if (code.isEmpty()) {
                continue;
            }
            String value = nextLine(data, pos);
            if (value == null) {
                break;
            }
            String v = value.trim();
            if ("0".equals(code)) {
                if (inLayer && name != null && color != null && color < 0) {
                    off.add(name);
                }
                inLayer = "LAYER".equalsIgnoreCase(v);
                name = null;
                color = null;
                continue;
            }
            if (inLayer) {
                if ("2".equals(code)) {
                    name = v;
                } else if ("62".equals(code)) {
                    try {
                        color = Integer.parseInt(v);
                    } catch (NumberFormatException ignored) {
                        color = null;
                    }
                }
            }
        }
        if (inLayer && name != null && color != null && color < 0) {
            off.add(name);
        }
        return off;
    }

    private static void addViewport(List<double[]> rects, double cx, double cy,                                    double viewHeight, double paperWidth, double paperHeight) {
        if (rects == null || viewHeight <= 0) {
            return;
        }
        double aspect = paperWidth > 0 && paperHeight > 0 ? paperWidth / paperHeight : 1.4142135623730951;
        double viewWidth = viewHeight * aspect;
        rects.add(new double[]{cx - viewWidth / 2, cy - viewHeight / 2,
                cx + viewWidth / 2, cy + viewHeight / 2});
    }

    private static String nextLine(byte[] data, int[] pos) {
        if (pos[0] >= data.length) {
            return null;
        }
        int start = pos[0];
        int end = start;
        while (end < data.length && data[end] != '\n' && data[end] != '\r') {
            end++;
        }
        String line = new String(data, start, end - start, java.nio.charset.StandardCharsets.ISO_8859_1);
        if (end < data.length) {
            if (data[end] == '\r' && end + 1 < data.length && data[end + 1] == '\n') {
                end++;
            }
            pos[0] = end + 1;
        } else {
            pos[0] = data.length;
        }
        return line;
    }

    private static double number(String value) {
        try {
            return Double.parseDouble(value.trim());
        } catch (NumberFormatException ex) {
            return 0;
        }
    }
}
