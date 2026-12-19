package com.downloader.desktop;

import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;

/**
 * Giữ yt-dlp luôn mới: YouTube đổi cách chặn thường xuyên nên bản cũ sẽ không tải được.
 * Chạy từ bản sao trong thư mục dữ liệu vì "yt-dlp -U" cần ghi đè chính file exe.
 */
@Slf4j
class YtDlpUpdater {

    private final Path bundled;
    private final Path exe;
    private final Path stampFile;

    YtDlpUpdater(Path bundled, Path binDir) {
        this.bundled = bundled;
        this.exe = binDir.resolve("yt-dlp.exe");
        this.stampFile = binDir.resolve("last-update.txt");
    }

    Path executable() {
        return exe;
    }

    /** Lần chạy đầu: chép bản kèm theo bộ cài sang thư mục dữ liệu */
    void install() throws IOException {
        if (Files.exists(exe)) return;
        Files.createDirectories(exe.getParent());
        Files.copy(bundled, exe);
    }

    /** Tự cập nhật tối đa 1 lần mỗi ngày, không có mạng thì bỏ qua */
    void updateDailyInBackground() {
        Thread t = new Thread(() -> {
            try {
                String today = LocalDate.now().toString();
                if (Files.exists(stampFile) && Files.readString(stampFile).trim().equals(today)) return;
                update();
            } catch (IOException e) {
                log.warn("Không tự cập nhật được yt-dlp: {}", e.getMessage());
            }
        }, "ytdlp-update");
        t.setDaemon(true);
        t.start();
    }

    /** @return thông báo kết quả cho người dùng */
    synchronized String update() {
        try {
            Process p = new ProcessBuilder(exe.toString(), "-U").redirectErrorStream(true).start();
            p.getOutputStream().close();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
            int exit = p.waitFor();
            log.info("yt-dlp -U (exit {}): {}", exit, out);
            if (exit != 0) return "Cập nhật yt-dlp không thành công, kiểm tra lại kết nối mạng.";
            Files.writeString(stampFile, LocalDate.now().toString());
            return out.contains("is up to date") ? "yt-dlp đang là bản mới nhất." : "Đã cập nhật yt-dlp.";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "Đã dừng cập nhật yt-dlp.";
        } catch (IOException e) {
            log.warn("Lỗi cập nhật yt-dlp", e);
            return "Cập nhật yt-dlp không thành công: " + e.getMessage();
        }
    }
}
