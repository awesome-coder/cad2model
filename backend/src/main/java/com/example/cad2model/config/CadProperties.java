package com.example.cad2model.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "cad")
public class CadProperties {

    private static final long MB = 1024L * 1024L;

    /** 解析结果保留时长（秒）。 */
    private long jobTtlSeconds = 1800;

    /** 允许上传的最大字节数（默认 256MB）。注意：单位是字节，不要再乘 1024*1024。 */
    private long maxUploadBytes = 256L * MB;

    /** 超大图纸返回给前端 2D 预览的最大图元数，超出时等间隔抽样。 */
    private int maxPreviewEntities = 150_000;

    /** 单次三维网格允许生成的最大三角面数（0 表示不限制）。默认 20 万面，约 20MB JSON，浏览器可承受。 */
    private long maxTriangles = 200_000;

    /** 圆/圆弧离散段数（整圆）。 */
    private int curveSegments = 48;

    private final Dwg dwg = new Dwg();

    public long getJobTtlSeconds() {
        return jobTtlSeconds;
    }

    public void setJobTtlSeconds(long jobTtlSeconds) {
        this.jobTtlSeconds = jobTtlSeconds;
    }

    public long getMaxUploadBytes() {
        return maxUploadBytes;
    }

    public void setMaxUploadBytes(long maxUploadBytes) {
        this.maxUploadBytes = maxUploadBytes;
    }

    public int getMaxPreviewEntities() {
        return maxPreviewEntities;
    }

    public void setMaxPreviewEntities(int maxPreviewEntities) {
        this.maxPreviewEntities = maxPreviewEntities;
    }

    public long getMaxTriangles() {
        return maxTriangles;
    }

    public void setMaxTriangles(long maxTriangles) {
        this.maxTriangles = maxTriangles;
    }

    public int getCurveSegments() {
        return curveSegments;
    }

    public void setCurveSegments(int curveSegments) {
        this.curveSegments = curveSegments;
    }

    public Dwg getDwg() {
        return dwg;
    }

    public static class Dwg {
        private boolean enabled = false;
        /** 外部转换命令，支持 {in} 与 {out} 占位符。 */
        private String command = "";

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getCommand() {
            return command;
        }

        public void setCommand(String command) {
            this.command = command;
        }
    }
}
