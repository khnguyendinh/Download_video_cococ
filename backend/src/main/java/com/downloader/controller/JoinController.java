package com.downloader.controller;

import com.downloader.model.JoinJob;
import com.downloader.service.JoinVideoService;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.io.File;
import java.util.List;
import java.util.Map;

/**
 * Ghép nhiều video thành 1 video tổng:
 *   POST /api/join/start        — { paths (đúng thứ tự ghép), mode: COPY|REENCODE, outputName }
 *   GET  /api/join/status/{id}  — trạng thái + phần trăm
 *   POST /api/join/cancel/{id}  — huỷ
 * Chọn file dùng chung GET /api/convert/pick?type=video.
 */
@RestController
@RequestMapping("/api/join")
@RequiredArgsConstructor
public class JoinController {

    private final JoinVideoService joinService;

    @PostMapping("/start")
    public ResponseEntity<?> start(@RequestBody StartRequest req) {
        if (req.getPaths() == null || req.getPaths().size() < 2) {
            return ResponseEntity.badRequest().body(Map.of("error", "Cần chọn ít nhất 2 video để ghép"));
        }
        for (String p : req.getPaths()) {
            if (!new File(p).isFile()) {
                return ResponseEntity.badRequest().body(Map.of("error", "Không tìm thấy file: " + p));
            }
        }
        return ResponseEntity.ok(joinService.start(req.getPaths(), req.getMode(), req.getOutputName()));
    }

    @GetMapping("/status/{id}")
    public ResponseEntity<?> status(@PathVariable String id) {
        JoinJob job = joinService.get(id);
        return job == null ? ResponseEntity.notFound().build() : ResponseEntity.ok(job);
    }

    @PostMapping("/cancel/{id}")
    public ResponseEntity<?> cancel(@PathVariable String id) {
        joinService.cancel(id);
        return ResponseEntity.ok(Map.of("cancelled", true));
    }

    @Data
    public static class StartRequest {
        private List<String> paths;
        private JoinJob.Mode mode;
        private String outputName;
    }
}
