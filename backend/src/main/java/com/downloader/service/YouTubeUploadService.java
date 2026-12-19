package com.downloader.service;

import com.downloader.model.UploadSession;
import com.downloader.model.UploadSession.UploadResult;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.api.client.googleapis.json.GoogleJsonResponseException;
import com.google.api.client.googleapis.media.MediaHttpUploader;
import com.google.api.client.http.InputStreamContent;
import com.google.api.services.youtube.YouTube;
import com.google.api.services.youtube.model.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.*;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Xử lý upload video lên YouTube:
 * - Upload tuần tự từng file
 * - Chế độ không công khai (unlisted), khai báo không dành cho trẻ em
 * - Thêm vào playlist chỉ định
 * - Phát SSE progress real-time
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class YouTubeUploadService {

    private final YouTubeAuthService authService;
    private final ObjectMapper objectMapper;
    private final UploadPersistenceService uploadPersistenceService;

    private Map<String, UploadSession> sessions = new ConcurrentHashMap<>();
    private final ExecutorService executor = Executors.newCachedThreadPool();

    /** Phiên đang chạy — trình duyệt tự nối lại SSE thì không được khởi động upload lần hai */
    private final Set<String> running = ConcurrentHashMap.newKeySet();

    @jakarta.annotation.PostConstruct
    public void init() {
        this.sessions = new ConcurrentHashMap<>(uploadPersistenceService.loadAll());
        // App bị tắt giữa chừng → để người dùng bấm "Tiếp tục"
        sessions.values().stream().filter(x -> "RUNNING".equals(x.getStatus()))
                .forEach(x -> x.setStatus("PAUSED"));
    }

    // ─────────────────────────────────────────────────────
    // Public API
    // ─────────────────────────────────────────────────────

    /** Tạo session mới, trả về sessionId (chưa bắt đầu upload) */
    public UploadSession createSession(String playlistId, List<String> filePaths) {
        UploadSession session = new UploadSession();
        session.setSessionId(UUID.randomUUID().toString());
        session.setPlaylistId(extractPlaylistId(playlistId));
        session.setFilePaths(filePaths);
        session.setTotalFiles(filePaths.size());
        session.setStatus("PENDING");
        sessions.put(session.getSessionId(), session);
        uploadPersistenceService.saveAll(sessions);
        log.info("[Upload] Tạo session {} với {} file(s)", session.getSessionId(), filePaths.size());
        return session;
    }

    public List<UploadSession> getSessions() {
        return new ArrayList<>(sessions.values());
    }

    public void removeSession(String sessionId) {
        uploadPersistenceService.deleteSession(sessionId, sessions);
    }

    /**
     * Đăng ký SSE emitter và BẮT ĐẦU upload ngay.
     * Frontend gọi SSE endpoint → upload tự động khởi động.
     */
    public SseEmitter registerEmitterAndStart(String sessionId, String playlistId) {
        UploadSession session = sessions.get(sessionId);
        if (session == null) {
            SseEmitter emitter = new SseEmitter(30_000L);
            try { emitter.send(SseEmitter.event().name("ERROR").data("{\"message\":\"Session không tồn tại\"}")); } catch (Exception ignored) {}
            emitter.complete();
            return emitter;
        }

        SseEmitter emitter = new SseEmitter(Long.MAX_VALUE);
        session.setEmitter(emitter);

        emitter.onTimeout(emitter::complete);
        emitter.onError(e -> log.warn("[Upload] SSE lỗi session {}: {}", sessionId, e.getMessage()));

        if ("DONE".equals(session.getStatus())) {
            sendEvent(session, "ALL_DONE", null);
            emitter.complete();
        } else if (running.add(sessionId)) {
            if (playlistId != null && !playlistId.isBlank()) session.setPlaylistId(extractPlaylistId(playlistId));
            executor.submit(() -> runUpload(session));
        }

        return emitter;
    }

    public UploadSession getSession(String sessionId) {
        return sessions.get(sessionId);
    }

    // ─────────────────────────────────────────────────────
    // Upload logic
    // ─────────────────────────────────────────────────────

    private void runUpload(UploadSession session) {
        session.setStatus("RUNNING");
        session.setStartedAt(LocalDateTime.now());
        sendEvent(session, "STATUS", null);

        try {
            YouTube youtube = authService.getYouTubeClient();

            // Chạy tiếp phiên dở: bỏ kết quả lỗi của file chưa lên YouTube để upload lại
            session.getResults().removeIf(r -> "FAILED".equals(r.getStatus()) && r.getVideoId() == null);
            session.setFailedFiles((int) session.getResults().stream().filter(r -> "FAILED".equals(r.getStatus())).count());

            // Kiểm tra playlist trước: nếu không dùng được thì dừng luôn, chưa upload video nào
            Set<String> existingTitles = new HashSet<>();
            if (!session.getPlaylistId().isBlank()) {
                sendEvent(session, "INFO", "Đang kiểm tra danh sách video đã có trong playlist...");
                try {
                    existingTitles = getPlaylistVideoTitles(youtube, session.getPlaylistId());
                } catch (Exception e) {
                    log.error("[Upload] Không đọc được playlist {}", session.getPlaylistId(), e);
                    pause(session, "Không dùng được playlist: " + friendlyError(e));
                    return;
                }
                String reason = addMissingToPlaylist(youtube, session);
                if (reason != null) {
                    pause(session, "Chưa thêm được vào playlist: " + reason);
                    return;
                }
                sendEvent(session, "INFO", "Tìm thấy " + existingTitles.size() + " video trong playlist.");
            }

            for (String rawPath : session.getFilePaths()) {
                String filePath = rawPath.trim();
                if (filePath.isEmpty() || alreadyUploaded(session, filePath)) continue;

                File file = new File(filePath);
                session.setCurrentFile(file.getName());
                session.setCurrentFileProgress(0);
                
                String title = file.getName().replaceAll("\\.[^.]+$", ""); // bỏ đuôi file (.mp4)
                title = title.replaceAll("\\.f\\d+$", ""); // bỏ đuôi format của yt-dlp (VD: .f399)
                title = title.replaceAll("[<>|｜]", "-"); // YouTube không cho phép dấu < >
                title = title.trim();
                if (title.length() > 95) {
                    title = title.substring(0, 95).trim();
                }

                String stopReason = null;
                UploadResult result = new UploadResult();
                result.setFilePath(filePath);
                result.setFileName(file.getName());

                // KIỂM TRA TRÙNG LẶP
                if (existingTitles.contains(title.trim())) {
                    sendEvent(session, "FILE_START", "Bỏ qua: " + file.getName() + " (Đã tồn tại trong playlist)");
                    result.setStatus("SUCCESS");
                    result.setVideoId("EXISTING"); // Mark as existing
                    session.setCompletedFiles(session.getCompletedFiles() + 1);
                    session.getResults().add(result);
                    uploadPersistenceService.saveAll(sessions);
                    continue;
                }

                sendEvent(session, "FILE_START", "Bắt đầu upload: " + file.getName());

                try {
                    if (!file.exists()) throw new FileNotFoundException("File không tồn tại: " + filePath);

                    String videoId = uploadFile(youtube, file, session, title);
                    result.setVideoId(videoId);
                    result.setStatus("SUCCESS");

                    if (!session.getPlaylistId().isBlank()) {
                        tryAddToPlaylist(youtube, result, session);
                        existingTitles.add(title.trim()); // Thêm vào cache để tránh upload đúp trong cùng 1 session
                        if (result.getPlaylistError() != null) {
                            stopReason = "Chưa thêm được vào playlist: " + result.getPlaylistError();
                        }
                    }

                    session.setCompletedFiles(session.getCompletedFiles() + 1);
                    sendEvent(session, "FILE_DONE", "Hoàn thành: " + file.getName());

                } catch (Exception e) {
                    log.error("[Upload] Lỗi upload file {}", filePath, e);
                    result.setStatus("FAILED");
                    result.setError(friendlyError(e));
                    // Hết hạn mức / kênh đạt giới hạn thì các file sau chắc chắn cũng lỗi
                    if (STOP_REASONS.contains(errorReason(e))) stopReason = result.getError();
                    session.setFailedFiles(session.getFailedFiles() + 1);
                    sendEvent(session, "FILE_ERROR", "Lỗi: " + file.getName() + " — " + result.getError());
                }

                session.getResults().add(result);
                uploadPersistenceService.saveAll(sessions);

                if (stopReason != null) {
                    pause(session, stopReason);
                    return;
                }
            }

            session.setStatus("DONE");
            session.setFinishedAt(LocalDateTime.now());
            saveUploadStatus(session); // Ghi upload_status.json vào folder
            uploadPersistenceService.saveAll(sessions);
            sendEvent(session, "ALL_DONE", "Upload hoàn tất! " + session.getCompletedFiles() + "/" + session.getTotalFiles() + " file thành công.");

        } catch (Exception e) {
            log.error("[Upload] Lỗi session upload", e);
            session.setStatus("FAILED");
            session.setFinishedAt(LocalDateTime.now());
            uploadPersistenceService.saveAll(sessions);
            sendEvent(session, "ERROR", "Lỗi: " + e.getMessage());
        } finally {
            running.remove(session.getSessionId());
            if (session.getEmitter() != null) {
                try { session.getEmitter().complete(); } catch (Exception ignored) {}
            }
        }
    }

    // ─────────────────────────────────────────────────────
    // upload_status.json
    // ─────────────────────────────────────────────────────

    /** Ghi upload_status.json vào thư mục chứa video */
    private void saveUploadStatus(UploadSession session) {
        if (session.getFilePaths() == null || session.getFilePaths().isEmpty()) return;
        try {
            // Lấy folder của file đầu tiên
            File firstFile = new File(session.getFilePaths().get(0));
            File folder = firstFile.getParentFile();
            if (folder == null || !folder.exists()) return;

            File statusFile = new File(folder, "upload_status.json");

            // Đọc status cũ nếu tồn tại (merge thêm vào, không ghi đè)
            java.util.Map<String, Object> statusMap = new java.util.LinkedHashMap<>();
            if (statusFile.exists()) {
                try {
                    statusMap = objectMapper.readValue(statusFile,
                        new com.fasterxml.jackson.core.type.TypeReference<java.util.Map<String, Object>>() {});
                } catch (Exception ignored) {}
            }

            // Cập nhật metadata
            statusMap.put("folderPath", folder.getAbsolutePath());
            statusMap.put("lastUploadAt", session.getFinishedAt().toString());
            statusMap.put("playlistId", session.getPlaylistId());

            // Merge results: ưu tiên giữ SUCCESS cũ, ghi đè nếu lần này SUCCESS
            @SuppressWarnings("unchecked")
            java.util.List<java.util.Map<String, Object>> existingResults =
                (java.util.List<java.util.Map<String, Object>>) statusMap.getOrDefault("results", new java.util.ArrayList<>());

            java.util.Map<String, java.util.Map<String, Object>> resultByFile = new java.util.LinkedHashMap<>();
            for (java.util.Map<String, Object> r : existingResults) {
                resultByFile.put((String) r.get("fileName"), r);
            }

            for (UploadSession.UploadResult r : session.getResults()) {
                java.util.Map<String, Object> entry = new java.util.LinkedHashMap<>();
                entry.put("fileName", r.getFileName());
                entry.put("filePath", r.getFilePath());
                entry.put("status", r.getStatus());
                entry.put("videoId", r.getVideoId());
                entry.put("error", r.getError());
                entry.put("uploadedAt", session.getFinishedAt().toString());

                // Giữ SUCCESS cũ, ghi đè chỉ khi lần này SUCCESS hoặc chưa có
                java.util.Map<String, Object> existing = resultByFile.get(r.getFileName());
                if (existing == null || "SUCCESS".equals(r.getStatus())) {
                    resultByFile.put(r.getFileName(), entry);
                }
            }

            statusMap.put("results", new java.util.ArrayList<>(resultByFile.values()));

            objectMapper.writerWithDefaultPrettyPrinter().writeValue(statusFile, statusMap);
            log.info("[Upload] Đã lưu upload_status.json tại {}", statusFile.getAbsolutePath());

        } catch (Exception e) {
            log.warn("[Upload] Không thể ghi upload_status.json: {}", e.getMessage());
        }
    }

    /**
     * Đọc upload_status.json trong folder (nếu có).
     * Trả về Map: fileName → {status, videoId, error, uploadedAt}
     */
    public java.util.Map<String, java.util.Map<String, Object>> readUploadStatus(String folderPath) {
        java.util.Map<String, java.util.Map<String, Object>> map = readStatusFile(folderPath);
        // Phiên bị ngắt giữa chừng chưa kịp ghi upload_status.json → lấy từ lịch sử để không upload trùng
        File folder = new File(folderPath);
        for (UploadSession s : sessions.values()) {
            for (UploadResult r : s.getResults()) {
                if (r.getVideoId() == null || !folder.equals(new File(r.getFilePath()).getParentFile())) continue;
                java.util.Map<String, Object> entry = new java.util.HashMap<>();
                entry.put("status", "SUCCESS");
                entry.put("videoId", r.getVideoId());
                entry.put("uploadedAt", String.valueOf(s.getStartedAt()));
                map.put(r.getFileName(), entry);
            }
        }
        return map;
    }

    private java.util.Map<String, java.util.Map<String, Object>> readStatusFile(String folderPath) {
        File statusFile = new File(folderPath, "upload_status.json");
        if (!statusFile.exists()) return new java.util.HashMap<>();
        try {
            java.util.Map<String, Object> statusMap = objectMapper.readValue(statusFile,
                new com.fasterxml.jackson.core.type.TypeReference<java.util.Map<String, Object>>() {});

            @SuppressWarnings("unchecked")
            java.util.List<java.util.Map<String, Object>> results =
                (java.util.List<java.util.Map<String, Object>>) statusMap.getOrDefault("results", java.util.Collections.emptyList());

            java.util.Map<String, java.util.Map<String, Object>> map = new java.util.LinkedHashMap<>();
            for (java.util.Map<String, Object> r : results) {
                // Có videoId tức là đã lên YouTube: coi là thành công để không upload trùng
                if ("FAILED".equals(r.get("status")) && r.get("videoId") != null) {
                    r.put("status", "SUCCESS");
                }
                map.put((String) r.get("fileName"), r);
            }
            return map;
        } catch (Exception e) {
            log.warn("[Upload] Không đọc được upload_status.json: {}", e.getMessage());
            return new java.util.HashMap<>();
        }
    }

    private Set<String> getPlaylistVideoTitles(YouTube youtube, String playlistId) throws IOException {
        Set<String> titles = new HashSet<>();
        if (playlistId == null || playlistId.isBlank()) return titles;
        String nextPageToken = null;
        do {
            PlaylistItemListResponse response = youtube.playlistItems()
                    .list(Collections.singletonList("snippet"))
                    .setPlaylistId(playlistId)
                    .setMaxResults(50L)
                    .setPageToken(nextPageToken)
                    .execute();
            for (PlaylistItem item : response.getItems()) {
                titles.add(item.getSnippet().getTitle().trim());
            }
            nextPageToken = response.getNextPageToken();
        } while (nextPageToken != null);
        return titles;
    }

    private static final Set<String> STOP_REASONS = Set.of("quotaExceeded", "uploadLimitExceeded");

    /** Dừng danh sách, giữ nguyên tiến độ để bấm "Tiếp tục" sau khi xử lý lỗi */
    private void pause(UploadSession session, String reason) {
        session.setStatus("PAUSED");
        session.setFinishedAt(LocalDateTime.now());
        saveUploadStatus(session);
        log.warn("[Upload] Tạm dừng phiên {}: {}", session.getSessionId(), reason);
        sendEvent(session, "PAUSED", "Đã dừng. " + reason);
        uploadPersistenceService.saveAll(sessions);
    }

    static boolean alreadyUploaded(UploadSession session, String filePath) {
        return session.getResults().stream()
                .anyMatch(r -> r.getVideoId() != null && filePath.equals(r.getFilePath()));
    }

    /** Video đã lên YouTube rồi thì lỗi playlist không được tính là lỗi upload, nếu không thử lại sẽ up trùng */
    private void tryAddToPlaylist(YouTube youtube, UploadResult result, UploadSession session) {
        try {
            addToPlaylist(youtube, result.getVideoId(), session.getPlaylistId());
            result.setPlaylistError(null);
            log.info("[Upload] Đã thêm video {} vào playlist {}", result.getVideoId(), session.getPlaylistId());
        } catch (Exception e) {
            log.error("[Upload] Video {} đã upload nhưng chưa thêm được vào playlist {}",
                    result.getVideoId(), session.getPlaylistId(), e);
            result.setPlaylistError(friendlyError(e));
            session.addLog("Đã upload nhưng chưa thêm được vào playlist: " + result.getFileName()
                    + " — " + result.getPlaylistError());
        }
    }

    /** Có videoId thật mà chưa vào playlist; bản cũ ghi trường hợp này là FAILED */
    static boolean missingInPlaylist(UploadResult r) {
        return r.getVideoId() != null && !"EXISTING".equals(r.getVideoId())
                && (r.getPlaylistError() != null || "FAILED".equals(r.getStatus()));
    }

    /**
     * Thêm vào playlist những video đã upload nhưng chưa thêm được, không upload lại.
     * @return số video vẫn còn thiếu
     */
    public long retryPlaylist(String sessionId, String playlistId) throws Exception {
        UploadSession session = sessions.get(sessionId);
        if (session == null) throw new IllegalArgumentException("Không tìm thấy phiên upload");
        String target = extractPlaylistId(playlistId == null || playlistId.isBlank() ? session.getPlaylistId() : playlistId);
        if (target.isBlank()) throw new IllegalArgumentException("Chưa có playlist");
        if (!running.add(sessionId)) throw new IllegalStateException("Phiên này đang chạy, hãy chờ xong rồi thử lại");
        try {
            session.setPlaylistId(target);
            addMissingToPlaylist(authService.getYouTubeClient(), session);
            return session.getResults().stream().filter(YouTubeUploadService::missingInPlaylist).count();
        } finally {
            running.remove(sessionId);
        }
    }

    /** @return lý do lỗi nếu chưa thêm được hết, null nếu đã đủ */
    private String addMissingToPlaylist(YouTube youtube, UploadSession session) {
        // Phiên của bản cũ lưu nguyên link Studio thay vì ID
        session.setPlaylistId(extractPlaylistId(session.getPlaylistId()));
        for (UploadResult r : session.getResults()) {
            if (!missingInPlaylist(r)) continue;
            if ("FAILED".equals(r.getStatus())) {
                r.setStatus("SUCCESS");
                r.setError(null);
                r.setPlaylistError("Chưa thêm vào playlist");
                session.setFailedFiles(Math.max(0, session.getFailedFiles() - 1));
                session.setCompletedFiles(session.getCompletedFiles() + 1);
            }
            tryAddToPlaylist(youtube, r, session);
            uploadPersistenceService.saveAll(sessions);
            // Một video lỗi thì các video sau cũng lỗi → dừng, lần sau thử lại
            if (r.getPlaylistError() != null) return r.getPlaylistError();
        }
        return null;
    }

    private static String errorReason(Exception e) {
        if (e instanceof GoogleJsonResponseException g && g.getDetails() != null
                && g.getDetails().getErrors() != null && !g.getDetails().getErrors().isEmpty()) {
            return Objects.toString(g.getDetails().getErrors().get(0).getReason(), "");
        }
        return "";
    }

    static String friendlyError(Exception e) {
        String reason = errorReason(e);
        return switch (reason) {
            case "" -> e.getMessage();
            case "quotaExceeded" -> "Hết hạn mức YouTube API của project Google hôm nay (quotaExceeded)";
            case "uploadLimitExceeded" -> "Kênh đã đạt giới hạn số video được đăng, chờ 24 giờ (uploadLimitExceeded)";
            case "playlistNotFound" -> "Không tìm thấy playlist, kiểm tra lại link (playlistNotFound)";
            case "playlistItemsNotAccessible", "forbidden" ->
                    "Không có quyền, kiểm tra playlist có thuộc kênh đang đăng nhập không (" + reason + ")";
            default -> ((GoogleJsonResponseException) e).getDetails().getMessage() + " (" + reason + ")";
        };
    }

    /** Nhận ID, link youtube.com/playlist?list=ID và link studio.youtube.com/playlist/ID/videos */
    static String extractPlaylistId(String input) {
        if (input == null) return "";
        Matcher m = Pattern.compile("(?:[?&]list=|/playlist/)([\\w-]+)").matcher(input);
        return m.find() ? m.group(1) : input.trim();
    }

    static Video buildMetadata(String title) {
        VideoStatus status = new VideoStatus();
        status.setPrivacyStatus("unlisted"); // Không công khai
        status.setSelfDeclaredMadeForKids(false); // "Không, nội dung này không dành cho trẻ em"

        VideoSnippet snippet = new VideoSnippet();
        snippet.setTitle(title);
        snippet.setDescription("Uploaded by YouTube Playlist Uploader");

        Video video = new Video();
        video.setStatus(status);
        video.setSnippet(snippet);
        return video;
    }

    private String uploadFile(YouTube youtube, File file, UploadSession session, String title) throws Exception {
        Video video = buildMetadata(title);

        // Media content
        InputStreamContent mediaContent = new InputStreamContent("video/*", new BufferedInputStream(new FileInputStream(file)));
        mediaContent.setLength(file.length());

        YouTube.Videos.Insert insert = youtube.videos()
                .insert(Arrays.asList("snippet", "status"), video, mediaContent);

        // Resumable upload + progress tracking
        MediaHttpUploader uploader = insert.getMediaHttpUploader();
        uploader.setDirectUploadEnabled(false);
        uploader.setChunkSize(MediaHttpUploader.MINIMUM_CHUNK_SIZE * 32); // ~8MB mỗi chunk

        uploader.setProgressListener(httpUploader -> {
            switch (httpUploader.getUploadState()) {
                case MEDIA_IN_PROGRESS -> {
                    double pct = httpUploader.getProgress() * 100;
                    session.setCurrentFileProgress(pct);
                    sendEvent(session, "FILE_PROGRESS", null);
                }
                case MEDIA_COMPLETE -> {
                    session.setCurrentFileProgress(100);
                    sendEvent(session, "FILE_PROGRESS", null);
                }
                default -> { /* ignore */ }
            }
        });

        Video returnedVideo = insert.execute();
        return returnedVideo.getId();
    }

    private void addToPlaylist(YouTube youtube, String videoId, String playlistId) throws Exception {
        ResourceId resourceId = new ResourceId();
        resourceId.setKind("youtube#video");
        resourceId.setVideoId(videoId);

        PlaylistItemSnippet itemSnippet = new PlaylistItemSnippet();
        itemSnippet.setPlaylistId(playlistId);
        itemSnippet.setResourceId(resourceId);

        PlaylistItem item = new PlaylistItem();
        item.setSnippet(itemSnippet);

        youtube.playlistItems().insert(Collections.singletonList("snippet"), item).execute();
    }

    // ─────────────────────────────────────────────────────
    // SSE helper
    // ─────────────────────────────────────────────────────

    private void sendEvent(UploadSession session, String eventName, String message) {
        if (message != null && !message.isEmpty()) {
            session.addLog(message);
        }
        
        if (session.getEmitter() == null) return;
        try {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("event", eventName);
            data.put("message", message);
            data.put("status", session.getStatus());
            data.put("totalFiles", session.getTotalFiles());
            data.put("completedFiles", session.getCompletedFiles());
            data.put("failedFiles", session.getFailedFiles());
            data.put("currentFile", session.getCurrentFile());
            data.put("currentFileProgress", Math.round(session.getCurrentFileProgress() * 10.0) / 10.0);
            data.put("results", session.getResults());
            data.put("logs", session.getLogs());

            String json = objectMapper.writeValueAsString(data);
            session.getEmitter().send(SseEmitter.event().name(eventName).data(json));
        } catch (Exception e) {
            log.warn("[Upload] SSE send lỗi: {}", e.getMessage());
        }
    }
}
