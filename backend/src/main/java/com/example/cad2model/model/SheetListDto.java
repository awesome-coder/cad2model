package com.example.cad2model.model;

import java.util.List;

/** /{jobId}/sheets 的响应：当前拆分方式 + 每张图纸的完整可显示数据。 */
public record SheetListDto(
        String jobId,
        String mode,
        String notice,
        List<SheetDto> sheets
) {
}
