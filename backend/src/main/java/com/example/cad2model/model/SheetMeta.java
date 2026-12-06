package com.example.cad2model.model;

/** 图纸拆分结果的轻量元数据，随 /convert 响应一起返回，不含图元。 */
public record SheetMeta(
        String id,
        String name,
        double[] bbox,
        long entityCount,
        String source,
        String label
) {
}
