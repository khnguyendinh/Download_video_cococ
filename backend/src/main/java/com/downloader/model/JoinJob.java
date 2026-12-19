package com.downloader.model;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * Một lượt ghép nhiều video thành 1 video tổng bằng ffmpeg.
 * Thứ tự ghép = thứ tự của {@link #inputs} (frontend đã sắp theo thời gian trong tên file).
 */
@Data
public class JoinJob {

    public enum Status { RUNNING, DONE, ERROR, CANCELLED }

    /** COPY: ghép thẳng không encode lại (nhanh, các video phải cùng codec/độ phân giải).
     *  REENCODE: encode lại về cùng 1 định dạng (chậm, ghép được video khác định dạng). */
    public enum Mode { COPY, REENCODE }

    @Data
    public static class Input {
        private String path;
        private String name;
        private double durationSec;
    }

    private String id;
    private Mode mode = Mode.COPY;
    private Status status = Status.RUNNING;
    private List<Input> inputs = new ArrayList<>();
    private String outputPath;
    private String phase = "Đang chuẩn bị...";
    private double progress;          // 0..100
    private double totalDurationSec;
    private String error;
    /** Khác null khi chọn COPY nhưng các video khác định dạng nên backend tự chuyển sang REENCODE. */
    private String autoReencodeReason;
}
