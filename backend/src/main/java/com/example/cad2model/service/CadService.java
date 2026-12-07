package com.example.cad2model.service;

import com.example.cad2model.config.CadProperties;
import com.example.cad2model.demo.DemoDxfFactory;
import com.example.cad2model.dxf.DxfParser;
import com.example.cad2model.model.EntityDto;
import com.example.cad2model.model.LayoutInfo;
import com.example.cad2model.model.LayerDto;
import com.example.cad2model.model.MeshPayload;
import com.example.cad2model.model.MeshRequest;
import com.example.cad2model.model.ParseResult;
import com.example.cad2model.model.SheetDto;
import com.example.cad2model.model.SheetListDto;
import com.example.cad2model.model.SheetMeta;
import com.example.cad2model.web.ApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 解析作业服务：解析 -> 图纸拆分 -> 缓存 -> 供 2D 分图 / 3D 拉伸 / 导出复用。
 * 单机内存实现，够用且无外部依赖；多实例部署时可换成 Redis / 对象存储。
 */
@Service
public class CadService {

    private static final Logger log = LoggerFactory.getLogger(CadService.class);
    private static final double MB = 1024d * 1024d;
    private static final String DEFAULT_COLOR = "#c9d1d9";

    private final CadProperties properties;
    private final ExtrusionService extrusionService;
    private final DwgConverter dwgConverter;
    private final Map<String, Job> jobs = new ConcurrentHashMap<>();

    public CadService(CadProperties properties, ExtrusionService extrusionService, DwgConverter dwgConverter) {
        this.properties = properties;
        this.extrusionService = extrusionService;
        this.dwgConverter = dwgConverter;
    }

    /** 作业缓存。sheets 只存完整图元的下标，切换拆分方式时重算，不复制图元对象。 */
    private static final class Job {
        volatile ParseResult preview;
        final List<EntityDto> full;
        final byte[] source;
        final Instant createdAt;
        final List<LayoutInfo> layouts;
        final Map<String, String> layerColors;
        final Set<String> frozenLayers;
        volatile List<SheetDef> sheets;
        volatile String sheetMode;
        volatile String sheetNotice;

        Job(ParseResult preview, List<EntityDto> full, byte[] source, Instant createdAt,
            List<LayoutInfo> layouts, Map<String, String> layerColors, Set<String> frozenLayers,
            List<SheetDef> sheets, String sheetMode, String sheetNotice) {
            this.preview = preview;
            this.full = full;
            this.source = source;
            this.createdAt = createdAt;
            this.layouts = layouts;
            this.layerColors = layerColors;
            this.frozenLayers = frozenLayers;
            this.sheets = sheets;
            this.sheetMode = sheetMode;
            this.sheetNotice = sheetNotice;
        }
    }

    // ------------------------------------------------------------------ 解析

    public ParseResult parse(byte[] bytes, String fileName) {
        long start = System.nanoTime();
        if (bytes == null || bytes.length == 0) {
            throw ApiException.badRequest("文件为空");
        }
        long max = properties.getMaxUploadBytes();
        if (bytes.length > max) {
            // 单位是字节，不能再乘 1024*1024（旧版这里算错，导致 servlet 的 64MB 才是实际瓶颈）
            throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, String.format(Locale.ROOT,
                    "文件 %.1f MB 超过 %.0f MB 限制。请在 CAD 中清理外部参照/另存精简 DXF，或调大 cad.max-upload-bytes",
                    bytes.length / MB, max / MB));
        }
        String name = fileName == null ? "drawing.dxf" : fileName;
        String lower = name.toLowerCase(Locale.ROOT);

        byte[] dxf;
        String format;
        if (lower.endsWith(".dxf")) {
            dxf = bytes;
            format = "DXF";
        } else if (lower.endsWith(".dwg")) {
            dxf = dwgConverter.toDxf(bytes, name);
            format = "DWG → DXF";
        } else {
            throw ApiException.unsupported("仅支持 .dxf / .dwg 文件，当前文件: " + name);
        }

        DxfParser.Result parsed = DxfParser.parse(dxf);
        List<EntityDto> full = parsed.entities();
        double[] rawBbox = bbox(full);
        // 初始视图优先用结构墙范围：大图纸里常有远离主图的家具/标注块，
        // 直接按全部图元算包围盒会把平面图缩成一个点。
        double[] bbox = viewBBox(full, rawBbox);
        List<LayerDto> layers = layers(full, parsed.layerColors(), parsed.frozenLayers());
        List<String> warnings = summarizeWarnings(parsed.warnings());

        SheetSplitter.SplitResult split = SheetSplitter.split(full, parsed.layouts(), SheetSplitter.MODE_AUTO);
        if (split.sheets().size() > 1) {
            warnings.add("检测到 " + split.sheets().size() + " 张图纸，可在左侧「图纸」面板中分别查看");
        }

        int cap = properties.getMaxPreviewEntities();
        List<EntityDto> previewEntities = full;
        if (cap > 0 && full.size() > cap) {
            previewEntities = sample(full, cap);
            warnings.add(String.format(Locale.ROOT,
                    "图纸共 %,d 个图元，2D 预览按等间隔抽样显示 %,d 个（避免浏览器卡死）；三维建模与 SVG 导出仍使用完整数据",
                    full.size(), cap));
        }

        String jobId = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        ParseResult result = new ParseResult(
                jobId, name, format, parsed.unitName(), parsed.unitToMm(),
                layers, previewEntities, bbox, parsed.counts(), List.copyOf(warnings),
                parsed.blockCount(), bytes.length, full.size(),
                metas(split.sheets(), full, bbox), split.mode(), split.notice());
        evictExpired();
        jobs.put(jobId, new Job(result, full, dxf, Instant.now(), parsed.layouts(),
                parsed.layerColors(), parsed.frozenLayers(),
                split.sheets(), split.mode(), split.notice()));
        log.info("解析完成 file={} size={}MB format={} entities={} preview={} layers={} blocks={} layouts={} sheets={}({}) 耗时={}ms",
                name, String.format(Locale.ROOT, "%.1f", bytes.length / MB), format, full.size(),
                previewEntities.size(), layers.size(), parsed.blockCount(), parsed.layouts().size(),
                split.sheets().size(), split.mode(), (System.nanoTime() - start) / 1_000_000);
        return result;
    }

    public ParseResult parseDemo() {
        byte[] bytes = DemoDxfFactory.dxf().getBytes(StandardCharsets.UTF_8);
        return parse(bytes, "demo-apartment.dxf");
    }

    public ParseResult require(String jobId) {
        return job(jobId).preview;
    }

    // ------------------------------------------------------------------ 图纸拆分

    /** 切换拆分方式并返回每张图纸的完整可显示数据（图元按图纸数分摊抽稀）。 */
    public SheetListDto sheets(String jobId, String requestedMode) {
        Job job = job(jobId);
        long start = System.nanoTime();
        String mode = SheetSplitter.normalize(requestedMode);
        SheetSplitter.SplitResult split = SheetSplitter.split(job.full, job.layouts, mode);
        job.sheets = split.sheets();
        job.sheetMode = split.mode();
        job.sheetNotice = split.notice();
        job.preview = withSheets(job.preview, split, job.full);

        int cap = properties.getMaxPreviewEntities();
        int perSheet = Math.max(2_000, Math.min(cap, cap / Math.max(1, split.sheets().size())));
        List<SheetDto> dtos = new ArrayList<>(split.sheets().size());
        for (SheetDef def : split.sheets()) {
            dtos.add(sheetDto(job, def, perSheet));
        }
        log.info("图纸拆分 job={} mode={} sheets={} 耗时={}ms", jobId, split.mode(),
                dtos.size(), (System.nanoTime() - start) / 1_000_000);
        return new SheetListDto(jobId, split.mode(), split.notice(), List.copyOf(dtos));
    }

    /** 单张图纸数据（前端切换图纸时可用，也可直接用 sheets() 一次性缓存）。 */
    public SheetDto sheet(String jobId, String sheetId) {
        Job job = job(jobId);
        SheetDef def = findSheet(job, sheetId);
        return sheetDto(job, def, properties.getMaxPreviewEntities());
    }

    private SheetDto sheetDto(Job job, SheetDef def, int cap) {
        List<EntityDto> all = subset(job.full, def.indices());
        List<EntityDto> shown = (cap > 0 && all.size() > cap) ? sample(all, cap) : all;
        double[] box = def.bbox();
        if (box == null) {
            box = "all".equals(def.id()) ? job.preview.bbox() : bbox(all);
        }
        if (box == null) {
            box = bbox(all);
        }
        return new SheetDto(def.id(), def.name(), box, all.size(), shown.size(),
                def.source(), def.label(), layers(all, job.layerColors, job.frozenLayers),
                shown, counts(all));
    }

    private static ParseResult withSheets(ParseResult r, SheetSplitter.SplitResult split,
                                         List<EntityDto> full) {
        return new ParseResult(r.jobId(), r.fileName(), r.format(), r.unitName(), r.unitToMm(),
                r.layers(), r.entities(), r.bbox(), r.counts(), r.warnings(), r.blockCount(),
                r.sizeBytes(), r.totalEntities(), metas(split.sheets(), full, r.bbox()),
                split.mode(), split.notice());
    }

    private static List<SheetMeta> metas(List<SheetDef> defs, List<EntityDto> full, double[] fallback) {
        List<SheetMeta> out = new ArrayList<>(defs.size());
        for (SheetDef d : defs) {
            double[] box = d.bbox();
            if (box == null) {
                // 整图这一张直接用解析结果的主范围（结构墙），避免少量远离主图的图元把包围盒撑大
                box = "all".equals(d.id()) ? fallback : bbox(subset(full, d.indices()));
            }
            if (box == null) {
                box = fallback;
            }
            out.add(new SheetMeta(d.id(), d.name(), box, d.size(), d.source(), d.label()));
        }
        return List.copyOf(out);
    }

    private static SheetDef findSheet(Job job, String sheetId) {
        if (sheetId == null || sheetId.isBlank() || "all".equals(sheetId)) {
            int[] all = new int[job.full.size()];
            for (int i = 0; i < all.length; i++) {
                all[i] = i;
            }
            return new SheetDef("all", "全部图元", job.preview.bbox(), "none", "整图", all);
        }
        for (SheetDef s : job.sheets) {
            if (s.id().equals(sheetId)) {
                return s;
            }
        }
        throw ApiException.badRequest("图纸不存在或已随拆分方式变更：" + sheetId + "，请重新获取图纸列表");
    }

    private static List<EntityDto> subset(List<EntityDto> full, int[] indices) {
        List<EntityDto> out = new ArrayList<>(indices.length);
        for (int i : indices) {
            out.add(full.get(i));
        }
        return out;
    }

    private static List<EntityDto> entitiesForSheet(Job job, String sheetId) {
        SheetDef def = findSheet(job, sheetId);
        if ("all".equals(def.id())) {
            return job.full;
        }
        return subset(job.full, def.indices());
    }

    // ------------------------------------------------------------------ 3D / 导出

    public MeshPayload mesh(String jobId, MeshRequest request) {
        Job job = job(jobId);
        long start = System.nanoTime();
        String sheetId = request == null ? null : request.sheetId();
        double[] region = RegionFilter.normalize(request == null ? null : request.region());
        List<EntityDto> source = entitiesForSheet(job, sheetId);
        // 框选区域：把图元裁剪到矩形内再拉伸；整图模式也裁到主视图范围，
        // 避免少量远离主图的墙/楼板块把三维相机拉得很远。
        List<EntityDto> scoped;
        if (region != null) {
            scoped = RegionFilter.clip(source, region);
        } else {
            double[] view = sheetId == null || sheetId.isBlank() || "all".equals(sheetId)
                    ? job.preview.bbox() : findSheet(job, sheetId).bbox();
            scoped = view == null ? source : RegionFilter.clip(source, view);
        }
        if (region != null && scoped.isEmpty()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "所选区域内没有图元，请重新框选，或切换到包含该区域的图纸");
        }
        MeshPayload mesh = extrusionService.build(scoped, request,
                job.preview.unitToMm(), properties.getCurveSegments(), properties.getMaxTriangles());
        if (mesh.triangleCount() == 0) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    region == null
                            ? "该图纸没有可拉伸的图元（仅含文字/点，或所选图层为空）"
                            : "所选区域内没有可拉伸的图元（仅含文字/点，或所选图层为空）");
        }
        if (region != null) {
            Map<String, Object> stats = new LinkedHashMap<>(mesh.stats());
            stats.put("region", List.of(region[0], region[1], region[2], region[3]));
            stats.put("regionUnitToMm", job.preview.unitToMm());
            stats.put("regionEntities", scoped.size());
            stats.put("sourceEntities", source.size());
            mesh = new MeshPayload(mesh.positions(), mesh.normals(), mesh.colors(), mesh.indices(),
                    mesh.vertexCount(), mesh.triangleCount(), mesh.bbox(), stats);
        }
        log.info("建模完成 job={} sheet={} region={} entities={}/{} triangles={} vertices={} truncated={} 耗时={}ms",
                jobId, sheetId == null ? "all" : sheetId,
                region == null ? "all" : String.format(Locale.ROOT, "%.1f,%.1f,%.1f,%.1f",
                        region[0], region[1], region[2], region[3]),
                scoped.size(), source.size(),
                mesh.triangleCount(), mesh.vertexCount(),
                mesh.stats().getOrDefault("truncated", false), (System.nanoTime() - start) / 1_000_000);
        return mesh;
    }

    /** SVG 导出使用完整图元（而不是抽稀预览），可限定某张拆分图纸。 */
    public ParseResult fullResult(String jobId, String sheetId) {
        Job job = job(jobId);
        ParseResult r = job.preview;
        List<EntityDto> es = (sheetId == null || sheetId.isBlank() || "all".equals(sheetId))
                ? job.full : entitiesForSheet(job, sheetId);
        double[] box = (sheetId == null || sheetId.isBlank() || "all".equals(sheetId))
                ? r.bbox() : findSheet(job, sheetId).bbox();
        return new ParseResult(r.jobId(), r.fileName(), r.format(), r.unitName(), r.unitToMm(),
                r.layers(), es, box == null ? bbox(es) : box, counts(es), r.warnings(),
                r.blockCount(), r.sizeBytes(), es.size(), r.sheets(), r.sheetMode(), r.sheetNotice());
    }

    public byte[] source(String jobId) {
        return job(jobId).source;
    }

    private Job job(String jobId) {
        Job job = jobs.get(jobId);
        if (job == null) {
            throw ApiException.gone("作业不存在或已过期（保留 " + properties.getJobTtlSeconds() + " 秒），请重新上传文件");
        }
        if (Instant.now().isAfter(job.createdAt.plusSeconds(properties.getJobTtlSeconds()))) {
            jobs.remove(jobId);
            throw ApiException.gone("作业已过期，请重新上传文件");
        }
        return job;
    }

    // ------------------------------------------------------------------ 统计

    private static List<String> summarizeWarnings(List<String> raw) {
        java.util.LinkedHashSet<String> plain = new java.util.LinkedHashSet<>();
        java.util.LinkedHashSet<String> missing = new java.util.LinkedHashSet<>();
        for (String w : raw) {
            if (w == null || w.isBlank()) {
                continue;
            }
            if (w.startsWith("块引用未找到定义:")) {
                missing.add(w.substring("块引用未找到定义:".length()).trim());
            } else {
                plain.add(w);
            }
        }
        List<String> out = new ArrayList<>(plain);
        if (!missing.isEmpty()) {
            List<String> names = new ArrayList<>(missing);
            String sample = names.size() <= 6 ? String.join("、", names)
                    : String.join("、", names.subList(0, 6)) + " 等 " + names.size() + " 个";
            out.add("块引用未找到定义: " + sample + "（已跳过，不影响已展开的图元）");
        }
        if (out.size() > 40) {
            int extra = out.size() - 40;
            out = new ArrayList<>(out.subList(0, 40));
            out.add("……另有 " + extra + " 条提示未显示");
        }
        return out;
    }

    private static double[] viewBBox(List<EntityDto> entities, double[] fallback) {
        List<EntityDto> walls = new ArrayList<>();
        for (EntityDto e : entities) {
            if (isPrimaryWallLayer(e.layer())) {
                walls.add(e);
            }
        }
        if (walls.size() < 5) {
            walls.clear();
            for (EntityDto e : entities) {
                if (isAnyWallLayer(e.layer())) {
                    walls.add(e);
                }
            }
        }
        if (walls.size() < 5) {
            return fallback;
        }
        double[] box = bbox(walls);
        if (box == null) {
            return fallback;
        }
        double padX = (box[2] - box[0]) * 0.03;
        double padY = (box[3] - box[1]) * 0.03;
        return new double[]{box[0] - padX, box[1] - padY, box[2] + padX, box[3] + padY};
    }

    private static boolean isPrimaryWallLayer(String layer) {
        String l = layer == null ? "" : layer.trim().toUpperCase(Locale.ROOT);
        return l.startsWith("WALL") || l.startsWith("A-WALL") || l.startsWith("S-WALL");
    }

    private static boolean isAnyWallLayer(String layer) {
        String l = layer == null ? "" : layer.toUpperCase(Locale.ROOT);
        return l.contains("WALL") || l.contains("墙");
    }

    private static List<EntityDto> sample(List<EntityDto> source, int cap) {
        List<EntityDto> out = new ArrayList<>(cap);
        double step = (double) source.size() / cap;
        for (int i = 0; i < cap; i++) {
            int index = (int) (i * step);
            out.add(source.get(Math.min(index, source.size() - 1)));
        }
        return out;
    }

    private static Map<String, Integer> counts(List<EntityDto> entities) {
        Map<String, Integer> m = new TreeMap<>();
        for (EntityDto e : entities) {
            m.merge(e.type(), 1, Integer::sum);
        }
        return m;
    }

    private static double[] bbox(List<EntityDto> entities) {
        double minX = Double.MAX_VALUE;
        double minY = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE;
        double maxY = -Double.MAX_VALUE;
        for (EntityDto e : entities) {
            for (double[] p : e.points()) {
                if (p[0] < minX) minX = p[0];
                if (p[1] < minY) minY = p[1];
                if (p[0] > maxX) maxX = p[0];
                if (p[1] > maxY) maxY = p[1];
            }
            if (e.radius() != null && e.radius() > 0 && !e.points().isEmpty()) {
                double[] c = e.points().get(0);
                double r = e.radius();
                if (c[0] - r < minX) minX = c[0] - r;
                if (c[1] - r < minY) minY = c[1] - r;
                if (c[0] + r > maxX) maxX = c[0] + r;
                if (c[1] + r > maxY) maxY = c[1] + r;
            }
        }
        if (minX > maxX) {
            return null;
        }
        return new double[]{minX, minY, maxX, maxY};
    }

    private static List<LayerDto> layers(List<EntityDto> entities, Map<String, String> colors, Set<String> frozen) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        Map<String, String> colorOf = new LinkedHashMap<>();
        for (EntityDto e : entities) {
            String layer = e.layer() == null ? "0" : e.layer();
            counts.merge(layer, 1, Integer::sum);
            colorOf.putIfAbsent(layer, e.color());
        }
        List<LayerDto> out = new ArrayList<>(counts.size());
        counts.forEach((name, count) -> out.add(new LayerDto(
                name,
                colors.getOrDefault(name, colorOf.getOrDefault(name, DEFAULT_COLOR)),
                count,
                frozen.contains(name))));
        out.sort((a, b) -> a.name().compareToIgnoreCase(b.name()));
        return out;
    }

    private void evictExpired() {
        Instant threshold = Instant.now().minusSeconds(properties.getJobTtlSeconds());
        jobs.entrySet().removeIf(e -> e.getValue().createdAt.isBefore(threshold));
    }
}
