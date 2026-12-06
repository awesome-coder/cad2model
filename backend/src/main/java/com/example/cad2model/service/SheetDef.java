package com.example.cad2model.service;

/**
 * 服务端内部的一张「图纸」定义。indices 指向完整图元列表的下标，避免为大图纸复制图元对象。
 *
 * @param bbox   显示范围（图框 / 视口 / 分区矩形），null 时由实际图元推算
 * @param source frame / layout / cluster / layer / overflow / none
 */
public record SheetDef(
        String id,
        String name,
        double[] bbox,
        String source,
        String label,
        int[] indices
) {
    public int size() {
        return indices.length;
    }
}
