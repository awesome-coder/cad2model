package com.example.cad2model.web;

import com.example.cad2model.export.GlbExporter;
import com.example.cad2model.export.ObjExporter;
import com.example.cad2model.export.SvgExporter;
import com.example.cad2model.model.MeshPayload;
import com.example.cad2model.model.MeshRequest;
import com.example.cad2model.model.ParseResult;
import com.example.cad2model.model.SheetDto;
import com.example.cad2model.model.SheetListDto;
import com.example.cad2model.service.CadService;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@RestController
@RequestMapping("/api/cad")
public class CadController {

    private final CadService cadService;

    public CadController(CadService cadService) {
        this.cadService = cadService;
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", "UP");
        body.put("service", "cad2model");
        return body;
    }

    /** 上传 DXF/DWG 并解析为 2D 图元，同时返回识别到的图纸清单（元数据）。 */
    @PostMapping(value = "/convert", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ParseResult convert(@RequestParam("file") MultipartFile file) throws IOException {
        return cadService.parse(file.getBytes(), file.getOriginalFilename());
    }

    /** 载入内置示例图纸。 */
    @PostMapping("/demo")
    public ParseResult demo() {
        return cadService.parseDemo();
    }

    @GetMapping("/{jobId}")
    public ParseResult get(@PathVariable String jobId) {
        return cadService.require(jobId);
    }

    /**
     * 图纸拆分列表。mode: auto(默认) / layout / frame / cluster / layer / none。
     * 返回的每张 SheetDto 自带抽稀后的 2D 图元，前端切换图纸无需再发请求。
     */
    @GetMapping("/{jobId}/sheets")
    public SheetListDto sheets(@PathVariable String jobId,
                               @RequestParam(required = false) String mode) {
        return cadService.sheets(jobId, mode);
    }

    /** 单张图纸的 2D 数据（完整抽稀上限，不做分摊）。 */
    @GetMapping("/{jobId}/sheet/{sheetId}")
    public SheetDto sheet(@PathVariable String jobId, @PathVariable String sheetId) {
        return cadService.sheet(jobId, sheetId);
    }

    /** 生成 3D 三角网格（JSON）。请求体可带 sheetId / region 只拉伸某张图纸或某个框选区域。 */
    @PostMapping("/{jobId}/mesh")
    public MeshPayload mesh(@PathVariable String jobId, @RequestBody(required = false) MeshRequest request) {
        return cadService.mesh(jobId, request);
    }

    /**
     * 导出：obj / glb / svg / dxf。
     * sheetId 可限定只导出某一张拆分图纸；region（minX,minY,maxX,maxY，图纸单位）可限定 OBJ/GLB 的三维范围。
     */
    @GetMapping("/{jobId}/export/{type}")
    public ResponseEntity<byte[]> export(@PathVariable String jobId,
                                         @PathVariable String type,
                                         @RequestParam(required = false) Double height,
                                         @RequestParam(required = false) Double thickness,
                                         @RequestParam(required = false) String sheetId,
                                         @RequestParam(required = false) String region,
                                         @RequestParam(required = false) Integer floors,
                                         @RequestParam(required = false) Double slabThickness,
                                         @RequestParam(required = false) Integer maxWidth,
                                         @RequestParam(required = false) Integer maxHeight) {
        ParseResult result = cadService.require(jobId);
        List<Double> regionValues = parseRegion(region);
        String base = baseName(result.fileName());
        String suffix = (sheetId == null || sheetId.isBlank() || "all".equals(sheetId))
                ? "" : "-" + sheetId.replaceAll("[^A-Za-z0-9_\\-]", "");
        if (regionValues != null) {
            suffix += "-region";
        }
        String ext = type.toLowerCase(Locale.ROOT);
        byte[] data;
        String mediaType;
        switch (ext) {
            case "obj" -> {
                data = ObjExporter.export(cadService.mesh(jobId,
                        new MeshRequest(height, thickness, null, null, null, sheetId, regionValues, floors, slabThickness)),
                        base + suffix);
                mediaType = "model/obj";
            }
            case "glb" -> {
                data = GlbExporter.export(cadService.mesh(jobId,
                        new MeshRequest(height, thickness, null, null, null, sheetId, regionValues, floors, slabThickness)));
                mediaType = "model/gltf-binary";
            }
            case "svg" -> {
                data = SvgExporter.export(cadService.fullResult(jobId, sheetId), maxWidth, maxHeight);
                mediaType = "image/svg+xml";
            }
            case "dxf" -> {
                data = cadService.source(jobId);
                mediaType = "application/dxf";
            }
            default -> throw ApiException.badRequest("不支持的导出类型: " + type + "（可选 obj/glb/svg/dxf）");
        }
        String fileName = base + suffix + (ext.equals("dxf") ? "-source.dxf" : "." + ext);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(mediaType))
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(fileName, StandardCharsets.UTF_8).build().toString())
                .body(data);
    }

    private static List<Double> parseRegion(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String[] parts = raw.split(",");
        if (parts.length != 4) {
            throw ApiException.badRequest("region 参数格式应为 minX,minY,maxX,maxY");
        }
        List<Double> values = new ArrayList<>(4);
        for (String part : parts) {
            try {
                values.add(Double.parseDouble(part.trim()));
            } catch (NumberFormatException ex) {
                throw ApiException.badRequest("region 参数含非法数字: " + part.trim());
            }
        }
        return values;
    }

    private static String baseName(String fileName) {
        String name = fileName == null ? "cad_model" : fileName;
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            name = name.substring(0, dot);
        }
        return name.replaceAll("[^A-Za-z0-9_.\\-]", "_");
    }
}
