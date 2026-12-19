package com.downloader.service;

import com.downloader.model.JoinJob;
import com.downloader.model.JoinJob.Input;
import com.downloader.model.JoinJob.Mode;
import com.downloader.model.JoinJob.Status;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Ghép nhiều video thành 1 video tổng bằng ffmpeg.
 * <ul>
 *   <li>COPY: concat demuxer + "-c copy" — không encode lại, rất nhanh, yêu cầu các file cùng codec/độ phân giải.</li>
 *   <li>REENCODE: concat filter, scale/pad về độ phân giải của video đầu tiên, encode H.264 + AAC.</li>
 * </ul>
 * File tổng được ghi ra file tạm ".part", xong mới đổi tên.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class JoinVideoService {

    private static final Pattern DURATION = Pattern.compile("Duration:\\s*(\\d+):(\\d{2}):(\\d{2}(?:\\.\\d+)?)");
    private static final Pattern VIDEO_SIZE = Pattern.compile("Stream #\\S+.*?Video:.*?,\\s*(\\d{2,5})x(\\d{2,5})");
    private static final Pattern HAS_AUDIO = Pattern.compile("Stream #\\S+.*?Audio:");
    private static final Pattern VIDEO_LINE = Pattern.compile("Stream #\\S+.*?Video:\\s*(\\w+)[^\\n]*?,\\s*(\\d{2,5})x(\\d{2,5})");

    /** Encoder GPU thử theo thứ tự, kèm tham số chất lượng; null = chưa dò. */
    private static final List<List<String>> GPU_ENCODERS = List.of(
            List.of("-c:v", "h264_nvenc", "-preset", "p4", "-rc", "vbr", "-cq", "21", "-b:v", "0"),
            List.of("-c:v", "h264_amf", "-quality", "speed", "-rc", "cqp", "-qp_i", "20", "-qp_p", "22", "-qp_b", "24"),
            List.of("-c:v", "h264_qsv", "-preset", "faster", "-global_quality", "21"));
    /** Encode bằng CPU chỉ dùng 1/2 số nhân để máy không bị đơ. */
    private static final List<String> CPU_ENCODER = List.of("-c:v", "libx264", "-preset", "superfast", "-crf", "21",
            "-threads", String.valueOf(Math.max(2, Runtime.getRuntime().availableProcessors() / 2)));
    private volatile List<String> videoEncoder;
    private static final Pattern AUDIO_LINE = Pattern.compile("Stream #\\S+.*?Audio:\\s*(\\w+)[^\\n]*?(\\d+)\\s*Hz,\\s*([^,\\n]+)");

    private final AudioToVideoService audioToVideoService;   // dùng chung cách tìm ffmpeg

    private final Map<String, JoinJob> jobs = new ConcurrentHashMap<>();
    private final Map<String, Process> runningProcess = new ConcurrentHashMap<>();
    private final Set<String> cancelRequested = ConcurrentHashMap.newKeySet();
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "join-video");
        t.setDaemon(true);
        return t;
    });

    public JoinJob start(List<String> paths, Mode mode, String outputName) {
        JoinJob job = new JoinJob();
        job.setId(UUID.randomUUID().toString());
        job.setMode(mode == null ? Mode.COPY : mode);
        for (String p : paths) {
            File f = new File(p);
            Input in = new Input();
            in.setPath(f.getAbsolutePath());
            in.setName(f.getName());
            job.getInputs().add(in);
        }
        job.setOutputPath(outputFor(new File(paths.get(0)), job.getMode(), outputName).getAbsolutePath());
        jobs.put(job.getId(), job);
        executor.submit(() -> runJob(job));
        return job;
    }

    public JoinJob get(String id) {
        return jobs.get(id);
    }

    public void cancel(String id) {
        JoinJob job = jobs.get(id);
        if (job == null || job.getStatus() != Status.RUNNING) return;
        cancelRequested.add(id);
        Process p = runningProcess.get(id);
        if (p != null) p.destroyForcibly();
    }

    @PreDestroy
    void shutdown() {
        runningProcess.values().forEach(Process::destroyForcibly);
        executor.shutdownNow();
    }

    // ─────────────────────────────────────────────────────

    private void runJob(JoinJob job) {
        File listFile = null;
        File temp = null;
        try {
            String ffmpeg = audioToVideoService.resolveFfmpeg();

            // 1. Đọc thông tin từng file
            List<String> probes = new ArrayList<>();
            double total = 0;
            for (int i = 0; i < job.getInputs().size(); i++) {
                checkCancel(job);
                Input in = job.getInputs().get(i);
                job.setPhase("Đọc thông tin file " + (i + 1) + "/" + job.getInputs().size());
                if (!new File(in.getPath()).isFile()) throw new IllegalStateException("Không tìm thấy file: " + in.getPath());
                String probe = probe(ffmpeg, in.getPath());
                probes.add(probe);
                in.setDurationSec(parseDuration(probe));
                total += in.getDurationSec();
            }
            job.setTotalDurationSec(total);

            // Ghép thẳng (copy) chỉ đúng khi mọi file cùng codec / độ phân giải / fps / định dạng audio.
            // Khác nhau thì ffmpeg vẫn "thành công" nhưng file ra bị hỏng → tự chuyển sang encode lại.
            if (job.getMode() == Mode.COPY) {
                String first = streamSignature(probes.get(0));
                for (int i = 1; i < probes.size(); i++) {
                    String sig = streamSignature(probes.get(i));
                    if (!sig.equals(first)) {
                        log.info("Video khác định dạng → encode lại. '{}' [{}] ≠ '{}' [{}]",
                                job.getInputs().get(0).getName(), first, job.getInputs().get(i).getName(), sig);
                        job.setMode(Mode.REENCODE);
                        job.setAutoReencodeReason("\"" + job.getInputs().get(i).getName()
                                + "\" khác định dạng với video đầu tiên (" + sig + " ≠ " + first + ")");
                        break;
                    }
                }
            }

            // Encode lại ra H.264/AAC: container gốc như .webm/.avi/.flv không chứa được → đổi sang .mp4
            File output = new File(job.getOutputPath());
            String outExt = extOf(output.getName()).toLowerCase();
            if (job.getMode() == Mode.REENCODE && !List.of(".mp4", ".mkv", ".mov", ".m4v").contains(outExt)) {
                String base = output.getName().substring(0, output.getName().length() - outExt.length());
                output = new File(output.getParentFile(), base + ".mp4");
                for (int i = 2; output.exists(); i++) output = new File(output.getParentFile(), base + " (" + i + ").mp4");
                job.setOutputPath(output.getAbsolutePath());
            }
            temp = new File(output.getAbsolutePath() + ".part" + extOf(output.getName()));

            // 2. Dựng lệnh ffmpeg
            List<String> cmd = new ArrayList<>(List.of(ffmpeg, "-hide_banner", "-y"));
            if (job.getMode() == Mode.COPY) {
                listFile = File.createTempFile("join-", ".txt");
                StringBuilder sb = new StringBuilder();
                for (Input in : job.getInputs()) {
                    sb.append("file '").append(in.getPath().replace("'", "'\\''")).append("'\n");
                }
                Files.writeString(listFile.toPath(), sb.toString(), StandardCharsets.UTF_8);
                cmd.addAll(List.of("-f", "concat", "-safe", "0", "-i", listFile.getAbsolutePath(),
                        "-map", "0:v?", "-map", "0:a?", "-c", "copy", "-avoid_negative_ts", "make_zero"));
            } else {
                buildReencode(cmd, job, probes);
            }
            if (output.getName().toLowerCase().endsWith(".mp4") || output.getName().toLowerCase().endsWith(".mov")) {
                cmd.addAll(List.of("-movflags", "+faststart"));
            }
            cmd.addAll(List.of("-progress", "pipe:1", "-nostats", temp.getAbsolutePath()));

            // 3. Chạy
            checkCancel(job);
            job.setPhase(job.getMode() == Mode.COPY ? "Đang ghép (không encode lại)..." : "Đang encode và ghép...");
            log.info("Ghép {} video ({}) → {}", job.getInputs().size(), job.getMode(), output.getAbsolutePath());
            runFfmpeg(job, cmd, total);

            Files.move(temp.toPath(), output.toPath(), StandardCopyOption.REPLACE_EXISTING);
            job.setProgress(100);
            job.setPhase("Hoàn tất");
            job.setStatus(Status.DONE);
            log.info("Ghép xong: {}", output.getAbsolutePath());
        } catch (Exception e) {
            if (temp != null) deleteQuietly(temp);
            if (cancelRequested.contains(job.getId())) {
                job.setStatus(Status.CANCELLED);
                job.setPhase("Đã huỷ");
            } else {
                log.warn("Ghép video lỗi: {}", e.getMessage());
                job.setStatus(Status.ERROR);
                job.setError(e.getMessage());
                job.setPhase("Lỗi");
            }
        } finally {
            if (listFile != null) deleteQuietly(listFile);
            cancelRequested.remove(job.getId());
            runningProcess.remove(job.getId());
        }
    }

    /**
     * Concat filter: mọi video scale + pad về độ phân giải của video đầu tiên, 30fps.
     * File nào không có audio thì chèn đoạn im lặng đúng thời lượng để concat không lệch.
     */
    private void buildReencode(List<String> cmd, JoinJob job, List<String> probes) {
        int w = 1920, h = 1080;
        Matcher m = VIDEO_SIZE.matcher(probes.get(0));
        if (m.find()) {
            w = Integer.parseInt(m.group(1)) / 2 * 2;
            h = Integer.parseInt(m.group(2)) / 2 * 2;
        }
        List<Input> inputs = job.getInputs();
        for (Input in : inputs) cmd.addAll(List.of("-i", in.getPath()));

        StringBuilder filter = new StringBuilder();
        StringBuilder concatIn = new StringBuilder();
        int extra = inputs.size();
        for (int i = 0; i < inputs.size(); i++) {
            // Video đã đúng độ phân giải thì không scale (scale 2K/4K tốn CPU nhất)
            Matcher size = VIDEO_SIZE.matcher(probes.get(i));
            boolean sameSize = size.find() && Integer.parseInt(size.group(1)) == w && Integer.parseInt(size.group(2)) == h;
            if (sameSize) {
                filter.append(String.format(Locale.ROOT, "[%d:v:0]setsar=1,format=yuv420p[v%d];", i, i));
            } else {
                filter.append(String.format(Locale.ROOT,
                        "[%d:v:0]scale=%d:%d:force_original_aspect_ratio=decrease,pad=%d:%d:(ow-iw)/2:(oh-ih)/2:color=black,"
                                + "setsar=1,format=yuv420p[v%d];", i, w, h, w, h, i));
            }
            String audioSrc;
            if (HAS_AUDIO.matcher(probes.get(i)).find()) {
                audioSrc = i + ":a:0";
            } else {
                double dur = Math.max(0.1, inputs.get(i).getDurationSec());
                cmd.addAll(List.of("-f", "lavfi", "-t", String.format(Locale.ROOT, "%.3f", dur),
                        "-i", "anullsrc=channel_layout=stereo:sample_rate=48000"));
                audioSrc = extra++ + ":a:0";
            }
            filter.append(String.format(Locale.ROOT,
                    "[%s]aresample=48000,aformat=sample_fmts=fltp:channel_layouts=stereo[a%d];", audioSrc, i));
            concatIn.append(String.format("[v%d][a%d]", i, i));
        }
        filter.append(concatIn).append("concat=n=").append(inputs.size()).append(":v=1:a=1[outv][outa]");

        cmd.addAll(List.of("-filter_complex", filter.toString(), "-map", "[outv]", "-map", "[outa]"));
        cmd.addAll(videoEncoder(cmd.get(0)));
        cmd.addAll(List.of("-c:a", "aac", "-b:a", "192k"));
    }

    /**
     * Dò encoder GPU 1 lần (encode thử 1 clip nhỏ với đúng tham số sẽ dùng),
     * không có GPU nào chạy được thì dùng libx264 superfast.
     */
    private List<String> videoEncoder(String ffmpeg) {
        List<String> enc = videoEncoder;
        if (enc != null) return enc;
        enc = CPU_ENCODER;
        for (List<String> gpu : GPU_ENCODERS) {
            List<String> test = new ArrayList<>(List.of(ffmpeg, "-hide_banner", "-v", "error",
                    "-f", "lavfi", "-i", "color=c=black:s=1280x720:d=0.5", "-vf", "format=yuv420p"));
            test.addAll(gpu);
            test.addAll(List.of("-f", "null", "-"));
            try {
                Process p = new ProcessBuilder(test).redirectErrorStream(true).start();
                p.getInputStream().readAllBytes();
                if (p.waitFor() == 0) { enc = gpu; break; }
            } catch (Exception ignored) { }
        }
        log.info("Encoder dùng để ghép video: {}", enc.get(1));
        videoEncoder = enc;
        return enc;
    }

    private void runFfmpeg(JoinJob job, List<String> cmd, double total) throws Exception {
        Process process = new ProcessBuilder(cmd).start();
        runningProcess.put(job.getId(), process);
        lowerPriority(process);
        if (cancelRequested.contains(job.getId())) process.destroyForcibly();

        Deque<String> errTail = new ArrayDeque<>();
        Thread errReader = new Thread(() -> {
            try (BufferedReader r = new BufferedReader(new InputStreamReader(process.getErrorStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
                    synchronized (errTail) {
                        errTail.addLast(line);
                        if (errTail.size() > 15) errTail.removeFirst();
                    }
                }
            } catch (Exception ignored) { }
        });
        errReader.setDaemon(true);
        errReader.start();

        try (BufferedReader r = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (total > 0 && line.startsWith("out_time_us=")) {
                    try {
                        double sec = Long.parseLong(line.substring(line.indexOf('=') + 1).trim()) / 1_000_000.0;
                        job.setProgress(Math.max(0, Math.min(99.9, sec / total * 100)));
                    } catch (NumberFormatException ignored) { }
                }
            }
        }
        int exit = process.waitFor();
        errReader.join(2000);

        if (exit != 0) {
            checkCancel(job);
            String tail;
            synchronized (errTail) { tail = String.join("\n", errTail); }
            String hint = job.getMode() == Mode.COPY
                    ? " — Các video có thể khác codec/độ phân giải, hãy thử chế độ \"Encode lại\"."
                    : "";
            throw new IllegalStateException("ffmpeg lỗi (exit " + exit + "): " + lastMeaningfulLine(tail) + hint);
        }
    }

    /** Tóm tắt định dạng stream, vd "h264 640x360 25fps | aac 44100Hz stereo". */
    private String streamSignature(String probe) {
        StringBuilder sb = new StringBuilder();
        Matcher v = VIDEO_LINE.matcher(probe);
        if (v.find()) {
            // Không so fps: video quay màn hình (Bandicam, OBS...) là VFR, fps trung bình mỗi file luôn khác nhau
            // nhưng ghép thẳng vẫn đúng vì timestamp được giữ nguyên.
            sb.append(v.group(1)).append(' ').append(v.group(2)).append('x').append(v.group(3));
        } else {
            sb.append("không có hình");
        }
        sb.append(" | ");
        Matcher a = AUDIO_LINE.matcher(probe);
        if (a.find()) {
            sb.append(a.group(1)).append(' ').append(a.group(2)).append("Hz ").append(a.group(3).trim());
        } else {
            sb.append("không có tiếng");
        }
        return sb.toString();
    }

    /**
     * Hạ ffmpeg xuống ưu tiên "BelowNormal": vẫn dùng hết CPU rảnh nhưng nhường cho trình duyệt / app khác,
     * nên máy không bị giật khi đang ghép. Java không tự đặt được priority trên Windows → gọi PowerShell.
     */
    private void lowerPriority(Process process) {
        if (!System.getProperty("os.name", "").toLowerCase().contains("win")) return;
        try {
            new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-Command",
                    "(Get-Process -Id " + process.pid() + ").PriorityClass = 'BelowNormal'")
                    .redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .start();
        } catch (Exception e) {
            log.debug("Không hạ được priority ffmpeg: {}", e.getMessage());
        }
    }

    private void checkCancel(JoinJob job) throws InterruptedException {
        if (cancelRequested.contains(job.getId())) throw new InterruptedException("Đã huỷ");
    }

    private String probe(String ffmpeg, String path) throws Exception {
        Process p = new ProcessBuilder(ffmpeg, "-hide_banner", "-i", path).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        p.waitFor();
        return out;
    }

    private double parseDuration(String probe) {
        Matcher m = DURATION.matcher(probe);
        if (!m.find()) return 0;
        return Integer.parseInt(m.group(1)) * 3600
                + Integer.parseInt(m.group(2)) * 60
                + Double.parseDouble(m.group(3));
    }

    private String lastMeaningfulLine(String tail) {
        String[] lines = tail.split("\n");
        for (int i = lines.length - 1; i >= 0; i--) {
            String l = lines[i].trim();
            if (!l.isEmpty() && !l.startsWith("Conversion failed")) return l;
        }
        return tail;
    }

    /**
     * File tổng nằm cùng thư mục với video đầu tiên.
     * Tên: theo người dùng nhập, mặc định "video_tong_yyyyMMdd_HHmmss".
     * Đuôi: COPY giữ đuôi của video đầu tiên (container phải chứa được codec gốc), REENCODE luôn .mp4.
     */
    private File outputFor(File first, Mode mode, String outputName) {
        String ext = mode == Mode.COPY ? extOf(first.getName()) : ".mp4";
        if (ext.isEmpty()) ext = ".mp4";
        String base = outputName == null ? "" : outputName.trim().replaceAll("[\\\\/:*?\"<>|]", "_");
        if (base.toLowerCase().endsWith(ext.toLowerCase())) base = base.substring(0, base.length() - ext.length());
        if (base.isBlank()) base = "video_tong_" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"));
        File out = new File(first.getAbsoluteFile().getParentFile(), base + ext);
        // Không ghi đè file đã có
        for (int i = 2; out.exists(); i++) {
            out = new File(first.getAbsoluteFile().getParentFile(), base + " (" + i + ")" + ext);
        }
        return out;
    }

    private static String extOf(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(dot) : "";
    }

    private static void deleteQuietly(File f) {
        try { Files.deleteIfExists(f.toPath()); } catch (Exception ignored) { }
    }
}
