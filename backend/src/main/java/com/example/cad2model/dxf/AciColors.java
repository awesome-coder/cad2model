package com.example.cad2model.dxf;

import java.util.Map;

/**
 * AutoCAD Color Index -> 十六进制颜色。
 * 这里实现最常用的 1-9 基色与 250-255 灰阶；其余索引回落到图层色，避免引入 256 项硬编码表。
 */
public final class AciColors {

    private static final Map<Integer, String> BASIC = Map.of(
            1, "#ff6b6b",   // red
            2, "#ffd93d",   // yellow
            3, "#6bcb77",   // green
            4, "#4dd0e1",   // cyan
            5, "#5b9cff",   // blue
            6, "#d17bff",   // magenta
            7, "#e6edf3",   // white / black
            8, "#8b949e",   // dark gray
            9, "#c9d1d9"    // light gray
    );

    private AciColors() {
    }

    public static String toHex(int aci) {
        String basic = BASIC.get(aci);
        if (basic != null) {
            return basic;
        }
        if (aci >= 250 && aci <= 255) {
            int v = switch (aci) {
                case 250 -> 0x33;
                case 251 -> 0x50;
                case 252 -> 0x69;
                case 253 -> 0x82;
                case 254 -> 0xb0;
                default -> 0xff;
            };
            return String.format("#%02x%02x%02x", v, v, v);
        }
        return null;
    }
}
