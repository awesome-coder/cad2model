package com.example.cad2model.model;

import java.util.List;
import java.util.Map;

/** 单张图纸的可显示数据（entities 超大时按 max-preview-entities 抽稀）。 */
public record SheetDto(
        String id,
        String name,
        double[] bbox,
        long entityCount,
        int previewCount,
        String source,
        String label,
        List<LayerDto> layers,
        List<EntityDto> entities,
        Map<String, Integer> counts
) {
}
