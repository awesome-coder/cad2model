package com.example.cad2model.export;

import com.example.cad2model.model.EntityDto;
import com.example.cad2model.model.ParseResult;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

/**
 * 把解析后的图元导出为 SVG 矢量图（白底黑线风格，适合打印/贴图）。
 */
public final class SvgExporter {

    private SvgExporter() {
    }

    public static byte[] export(ParseResult result) {
        return export(result, 1920, 1080);
    }

    /**
     * @param maxWidth  导出 SVG 的最大显示宽度（CSS px），null / <=0 时用 1920
     * @param maxHeight 导出 SVG 的最大显示高度（CSS px），null / <=0 时用 1080
     */
    public static byte[] export(ParseResult result, Integer maxWidth, Integer maxHeight) {
        double[] bbox = result.bbox();
        if (bbox == null) {
            throw new IllegalStateException("图纸为空，无法导出 SVG");
        }
        double w = Math.max(bbox[2] - bbox[0], 1e-6);
        double h = Math.max(bbox[3] - bbox[1], 1e-6);
        double pad = Math.max(w, h) * 0.02;
        double stroke = Math.max(w, h) / 1200.0;
        double maxY = bbox[3] + pad;

        double drawW = w + pad * 2;
        double drawH = h + pad * 2;
        int limitW = maxWidth == null || maxWidth <= 0 ? 1920 : maxWidth;
        int limitH = maxHeight == null || maxHeight <= 0 ? 1080 : maxHeight;
        // 只缩不裁：按比例缩放到屏幕内；viewBox 保持图纸坐标，矢量细节不丢失
        double scale = Math.min((double) limitW / drawW, (double) limitH / drawH);
        int outW = Math.max(1, (int) Math.floor(drawW * scale));
        int outH = Math.max(1, (int) Math.floor(drawH * scale));

        StringBuilder sb = new StringBuilder(1 << 16);
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        sb.append(String.format(Locale.ROOT,
                "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"%.3f %.3f %.3f %.3f\" "
                        + "width=\"%d\" height=\"%d\">\n",
                bbox[0] - pad, bbox[1] - pad, drawW, drawH, outW, outH));
        sb.append("<rect x=\"").append(fmt(bbox[0] - pad)).append("\" y=\"").append(fmt(bbox[1] - pad))
                .append("\" width=\"").append(fmt(w + pad * 2)).append("\" height=\"").append(fmt(h + pad * 2))
                .append("\" fill=\"#ffffff\"/>\n");
        sb.append("<g fill=\"none\" stroke-linecap=\"round\" stroke-linejoin=\"round\" stroke-width=\"")
                .append(fmt(stroke)).append("\">\n");

        for (EntityDto e : result.entities()) {
            String color = readable(e.color());
            switch (e.type()) {
                case "LINE" -> {
                    double[] a = e.points().get(0);
                    double[] b = e.points().get(1);
                    sb.append("<line x1=\"").append(fmt(a[0])).append("\" y1=\"").append(fmt(maxY - a[1]))
                            .append("\" x2=\"").append(fmt(b[0])).append("\" y2=\"").append(fmt(maxY - b[1]))
                            .append("\" stroke=\"").append(color).append("\"/>\n");
                }
                case "POLYLINE" -> {
                    sb.append(e.closed() ? "<polygon points=\"" : "<polyline points=\"");
                    sb.append(points(e.points(), maxY));
                    sb.append("\" stroke=\"").append(color).append("\"/>\n");
                }
                case "CIRCLE" -> {
                    double[] c = e.points().get(0);
                    sb.append("<circle cx=\"").append(fmt(c[0])).append("\" cy=\"").append(fmt(maxY - c[1]))
                            .append("\" r=\"").append(fmt(e.radius())).append("\" stroke=\"").append(color)
                            .append("\"/>\n");
                }
                case "ARC" -> {
                    double[] c = e.points().get(0);
                    double r = e.radius();
                    double s = Math.toRadians(e.startAngle() == null ? 0 : e.startAngle());
                    double t = Math.toRadians(e.endAngle() == null ? 0 : e.endAngle());
                    while (t <= s) {
                        t += Math.PI * 2;
                    }
                    double sweep = Math.min(t - s, Math.PI * 2);
                    double x1 = c[0] + r * Math.cos(s);
                    double y1 = c[1] + r * Math.sin(s);
                    double x2 = c[0] + r * Math.cos(s + sweep);
                    double y2 = c[1] + r * Math.sin(s + sweep);
                    sb.append("<path d=\"M ").append(fmt(x1)).append(' ').append(fmt(maxY - y1))
                            .append(" A ").append(fmt(r)).append(' ').append(fmt(r))
                            .append(" 0 ").append(sweep > Math.PI ? 1 : 0).append(" 0 ")
                            .append(fmt(x2)).append(' ').append(fmt(maxY - y2))
                            .append("\" stroke=\"").append(color).append("\"/>\n");
                }
                case "FACE3D" -> {
                    sb.append("<polygon points=\"").append(points(e.points(), maxY)).append("\" stroke=\"")
                            .append(color).append("\"/>\n");
                }
                case "TEXT" -> {
                    double[] p = e.points().get(0);
                    double size = e.textHeight() == null ? stroke * 12 : e.textHeight();
                    sb.append("<text x=\"").append(fmt(p[0])).append("\" y=\"").append(fmt(maxY - p[1]))
                            .append("\" font-family=\"Helvetica,Arial,sans-serif\" font-size=\"").append(fmt(size))
                            .append("\" fill=\"").append(color).append("\" stroke=\"none\"");
                    if (e.rotation() != null && Math.abs(e.rotation()) > 1e-6) {
                        sb.append(" transform=\"rotate(").append(fmt(-e.rotation())).append(' ')
                                .append(fmt(p[0])).append(' ').append(fmt(maxY - p[1])).append(")\"");
                    }
                    sb.append('>').append(escape(e.text())).append("</text>\n");
                }
                default -> {
                    // POINT 等忽略
                }
            }
        }
        sb.append("</g>\n</svg>\n");
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static String points(List<double[]> pts, double maxY) {
        StringBuilder sb = new StringBuilder(pts.size() * 18);
        for (int i = 0; i < pts.size(); i++) {
            if (i > 0) {
                sb.append(' ');
            }
            sb.append(fmt(pts.get(i)[0])).append(',').append(fmt(maxY - pts.get(i)[1]));
        }
        return sb.toString();
    }

    /** 深色画布配色转成白底可读的颜色：过亮的颜色改为深灰。 */
    private static String readable(String hex) {
        if (hex == null || hex.length() != 7) {
            return "#2f3a45";
        }
        try {
            int r = Integer.parseInt(hex.substring(1, 3), 16);
            int g = Integer.parseInt(hex.substring(3, 5), 16);
            int b = Integer.parseInt(hex.substring(5, 7), 16);
            double lum = (0.299 * r + 0.587 * g + 0.114 * b) / 255.0;
            return lum > 0.78 ? "#2f3a45" : hex;
        } catch (NumberFormatException ex) {
            return "#2f3a45";
        }
    }

    private static String escape(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static String fmt(double v) {
        return String.format(Locale.ROOT, "%.3f", v);
    }
}
