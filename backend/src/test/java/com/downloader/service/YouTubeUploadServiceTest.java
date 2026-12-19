package com.downloader.service;

import com.downloader.model.UploadSession.UploadResult;
import com.google.api.client.json.gson.GsonFactory;
import com.google.api.services.youtube.model.Video;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class YouTubeUploadServiceTest {

    @Test
    void videoKhongCongKhaiVaKhongDanhChoTreEm() throws Exception {
        Video video = YouTubeUploadService.buildMetadata("Bài 1 - tính LOT");
        String json = GsonFactory.getDefaultInstance().toString(video);

        assertTrue(json.contains("\"privacyStatus\":\"unlisted\""), json);
        assertTrue(json.contains("\"selfDeclaredMadeForKids\":false"), json);
        assertTrue(json.contains("\"title\":\"Bài 1 - tính LOT\""), json);
    }

    @Test
    void chiThemLaiVideoDaUploadMaChuaVaoPlaylist() {
        assertTrue(YouTubeUploadService.missingInPlaylist(result("FAILED", "abc", null)));      // dữ liệu bản cũ
        assertTrue(YouTubeUploadService.missingInPlaylist(result("SUCCESS", "abc", "hết quota")));
        assertFalse(YouTubeUploadService.missingInPlaylist(result("SUCCESS", "abc", null)));
        assertFalse(YouTubeUploadService.missingInPlaylist(result("FAILED", null, null)));      // chưa lên YouTube
        assertFalse(YouTubeUploadService.missingInPlaylist(result("SUCCESS", "EXISTING", null)));
    }

    private static UploadResult result(String status, String videoId, String playlistError) {
        UploadResult r = new UploadResult();
        r.setStatus(status);
        r.setVideoId(videoId);
        r.setPlaylistError(playlistError);
        return r;
    }

    @Test
    void nhanCaLinkLanIdPlaylist() {
        assertEquals("PLab-_1", YouTubeUploadService.extractPlaylistId("https://www.youtube.com/playlist?list=PLab-_1"));
        assertEquals("PLab-_1", YouTubeUploadService.extractPlaylistId("https://www.youtube.com/watch?v=x&list=PLab-_1&index=2"));
        assertEquals("PLab-_1", YouTubeUploadService.extractPlaylistId("  PLab-_1 "));
        assertEquals("PLab-_1", YouTubeUploadService.extractPlaylistId("https://studio.youtube.com/playlist/PLab-_1/videos"));
        assertEquals("", YouTubeUploadService.extractPlaylistId(null));
    }
}
