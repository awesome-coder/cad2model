package com.example.cad2model.model;

import java.util.List;
import java.util.Map;

/**
 * 一次解析作业的结果。jobId 用于后续 3D 拉伸与导出接口。
 *
 * <p>超大图纸时 entities 只返回等间隔抽样后的预览图元（受 cad.max-preview-entities 控制），
 * {@link #totalEntities()} 是服务端解析到的完整图元数；3D 建模与 SVG 导出始终使用完整数据。</p>
 *
 * <p>{@link #sheets()} 是轻量图纸清单（不含图元），完整分图数据由 GET /{jobId}/sheets 返回。</p>
 */
public record ParseResult(
        String jobId,
        String fileName,
        String format,
        String unitName,
        double unitToMm,
        List<LayerDto> layers,
        List<EntityDto> entities,
        /** [minX, minY, maxX, maxY]，无图元时为 null。 */
        double[] bbox,
        Map<String, Integer> counts,
        List<String> warnings,
        int blockCount,
        long sizeBytes,
        long totalEntities,
        List<SheetMeta> sheets,
        /** 实际生效的拆分方式：auto/layout/frame/cluster/layer/none。 */
        String sheetMode,
        String sheetNotice
) {
    /** 兼容旧调用：未抽稀时总数等于返回图元数。 */
    public ParseResult(String jobId, String fileName, String format, String unitName, double unitToMm,
                       List<LayerDto> layers, List<EntityDto> entities, double[] bbox,
                       Map<String, Integer> counts, List<String> warnings, int blockCount, long sizeBytes) {
        this(jobId, fileName, format, unitName, unitToMm, layers, entities, bbox, counts, warnings,
                blockCount, sizeBytes, entities.size(), List.of(), "none", null);
    }

    /** 带完整图元数、但不带图纸拆分信息。 */
    public ParseResult(String jobId, String fileName, String format, String unitName, double unitToMm,
                       List<LayerDto> layers, List<EntityDto> entities, double[] bbox,
                       Map<String, Integer> counts, List<String> warnings, int blockCount,
                       long sizeBytes, long totalEntities) {
        this(jobId, fileName, format, unitName, unitToMm, layers, entities, bbox, counts, warnings,
                blockCount, sizeBytes, totalEntities, List.of(), "none", null);
    }
}
