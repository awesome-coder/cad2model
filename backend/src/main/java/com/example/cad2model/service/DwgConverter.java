package com.example.cad2model.service;

import com.example.cad2model.config.CadProperties;
import com.example.cad2model.web.ApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * DWG -> DXF 外部转换适配器。
 *
 * <p>DWG 是 Autodesk 私有二进制格式，Java 侧没有合规的开源实现。工程上通用做法是调用外部转换器，
 * 例如 ODA File Converter（免费）、LibreDWG 的 dwg2dxf、或国产 CAD 的命令行工具。</p>
 *
 * <p>配置示例（application.yml）：</p>
 * <pre>
 * cad:
 *   dwg:
 *     enabled: true
 *     command: "ODAFileConverter {in} {out} ACAD2018 DXF 0 1"
 * </pre>
 */
@Component
public class DwgConverter {

    private static final Logger log = LoggerFactory.getLogger(DwgConverter.class);
    private static final long TIMEOUT_SECONDS = 120;

    private final CadProperties properties;

    public DwgConverter(CadProperties properties) {
        this.properties = properties;
    }

    public boolean available() {
        CadProperties.Dwg cfg = properties.getDwg();
        return cfg.isEnabled() && cfg.getCommand() != null && !cfg.getCommand().isBlank();
    }

    public byte[] toDxf(byte[] dwg, String fileName) {
        if (!available()) {
            throw ApiException.unsupported(
                    "DWG 为闭源二进制格式，需先配置外部转换器（如 ODA File Converter）并设置 cad.dwg.enabled=true；"
                            + "也可以直接在 CAD 中「另存为 DXF」后上传");
        }
        Path dir = null;
        try {
            dir = Files.createTempDirectory("cad2model-");
            String base = (fileName == null ? "drawing" : fileName.replaceAll("\\.[^.]*$", ""))
                    .replaceAll("[^A-Za-z0-9_.-]", "_");
            Path in = dir.resolve(base + ".dwg");
            Path out = dir.resolve(base + ".dxf");
            Files.write(in, dwg);

            String command = properties.getDwg().getCommand()
                    .replace("{in}", in.toAbsolutePath().toString())
                    .replace("{out}", out.toAbsolutePath().toString());
            log.info("执行 DWG 转换: {}", command);

            Process process = new ProcessBuilder("/bin/sh", "-c", command)
                    .directory(dir.toFile())
                    .redirectErrorStream(true)
                    .start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            boolean finished = process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                throw new ApiException(HttpStatus.GATEWAY_TIMEOUT, "DWG 转换超时（>" + TIMEOUT_SECONDS + "s）");
            }
            if (process.exitValue() != 0 || !Files.exists(out)) {
                throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR,
                        "DWG 转换失败：" + abbreviate(output));
            }
            return Files.readAllBytes(out);
        } catch (IOException ex) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "DWG 转换器调用失败: " + ex.getMessage());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "DWG 转换被中断");
        } finally {
            deleteQuietly(dir);
        }
    }

    private static String abbreviate(String s) {
        if (s == null) {
            return "";
        }
        String trimmed = s.trim();
        return trimmed.length() > 400 ? trimmed.substring(0, 400) + "..." : trimmed;
    }

    private static void deleteQuietly(Path dir) {
        if (dir == null) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // 忽略临时文件清理失败
                }
            });
        } catch (IOException ignored) {
            // 忽略
        }
    }
}
