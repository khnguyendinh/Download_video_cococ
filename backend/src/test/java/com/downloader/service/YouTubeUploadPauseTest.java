package com.downloader.service;

import com.downloader.model.UploadSession;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.api.client.http.LowLevelHttpRequest;
import com.google.api.client.http.LowLevelHttpResponse;
import com.google.api.client.json.gson.GsonFactory;
import com.google.api.client.testing.http.MockHttpTransport;
import com.google.api.client.testing.http.MockLowLevelHttpRequest;
import com.google.api.client.testing.http.MockLowLevelHttpResponse;
import com.google.api.services.youtube.YouTube;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Gặp lỗi playlist thì dừng danh sách, bấm Tiếp tục thì không upload trùng */
class YouTubeUploadPauseTest {

    @TempDir
    Path dir;

    private final FakeYouTube fake = new FakeYouTube();
    private YouTubeUploadService service;
    private List<String> files;

    @BeforeEach
    void setUp() throws Exception {
        YouTubeAuthService auth = mock(YouTubeAuthService.class);
        when(auth.getYouTubeClient()).thenReturn(
                new YouTube.Builder(fake, GsonFactory.getDefaultInstance(), null).setApplicationName("test").build());
        service = new YouTubeUploadService(auth, new ObjectMapper().findAndRegisterModules(), mock(UploadPersistenceService.class));
        files = new ArrayList<>();
        for (String name : List.of("a.mp4", "b.mp4", "c.mp4")) {
            files.add(Files.writeString(dir.resolve(name), "video").toString());
        }
    }

    @Test
    void hetHanMucTuDauThiKhongUploadVideoNao() throws Exception {
        fake.listFails = true;
        UploadSession s = run(service.createSession("PL1", files));

        assertEquals("PAUSED", s.getStatus());
        assertEquals(0, fake.uploads);
    }

    @Test
    void loiThemPlaylistThiDungRoiTiepTucKhongUpTrung() throws Exception {
        fake.insertFails = true;
        UploadSession s = run(service.createSession("https://studio.youtube.com/playlist/PL1/videos", files));
        assertEquals("PAUSED", s.getStatus());
        assertEquals(1, fake.uploads);
        assertEquals("SUCCESS", service.readUploadStatus(dir.toString()).get("a.mp4").get("status"));

        fake.insertFails = false;
        run(s);
        assertEquals("DONE", s.getStatus());
        assertEquals(3, fake.uploads);
        assertEquals(List.of("v1", "v2", "v3"), fake.inPlaylist);
        assertEquals(3, s.getCompletedFiles());
        assertEquals(0, s.getFailedFiles());

        run(s); // trình duyệt nối lại sau khi xong
        assertEquals(3, fake.uploads);
    }

    @Test
    void phienCuaBanCuGhiFailedDuDaLenYouTube() throws Exception {
        UploadSession s = service.createSession("https://studio.youtube.com/playlist/PL1/videos", files);
        s.setPlaylistId("https://studio.youtube.com/playlist/PL1/videos");
        s.setStatus("PAUSED");
        UploadSession.UploadResult old = new UploadSession.UploadResult();
        old.setFilePath(files.get(0));
        old.setFileName("a.mp4");
        old.setVideoId("old1");
        old.setStatus("FAILED");
        s.getResults().add(old);
        s.setFailedFiles(1);

        run(s);
        assertEquals("DONE", s.getStatus());
        assertEquals(2, fake.uploads);
        assertEquals(List.of("old1", "v1", "v2"), fake.inPlaylist);
        assertEquals(3, s.getCompletedFiles());
        assertEquals(0, s.getFailedFiles());
    }

    private UploadSession run(UploadSession s) throws Exception {
        boolean done = "DONE".equals(s.getStatus());
        if (!done) s.setStatus("PENDING");
        service.registerEmitterAndStart(s.getSessionId(), null);
        for (int i = 0; i < 100 && !done; i++) {
            Thread.sleep(50);
            done = List.of("DONE", "PAUSED", "FAILED").contains(s.getStatus());
        }
        Thread.sleep(200); // chờ khối finally
        return s;
    }

    private static class FakeYouTube extends MockHttpTransport {
        boolean listFails, insertFails;
        int uploads;
        final List<String> inPlaylist = new ArrayList<>();

        @Override
        public LowLevelHttpRequest buildRequest(String method, String url) {
            return new MockLowLevelHttpRequest(url) {
                @Override
                public LowLevelHttpResponse execute() throws java.io.IOException {
                    if (url.contains("/playlistItems")) {
                        if (method.equals("GET")) return listFails ? quota() : json("{\"items\":[]}");
                        if (insertFails) return quota();
                        assertTrue(getContentAsString().contains("\"playlistId\":\"PL1\""));
                        inPlaylist.add(getContentAsString().replaceAll(".*\"videoId\":\"([^\"]+)\".*", "$1"));
                        return json("{}");
                    }
                    if (method.equals("POST")) return json("{}").addHeader("Location", "https://upload.test/session");
                    uploads++;
                    return json("{\"id\":\"v" + uploads + "\"}");
                }
            };
        }

        private static MockLowLevelHttpResponse json(String body) {
            return new MockLowLevelHttpResponse().setStatusCode(200).setContentType("application/json").setContent(body);
        }

        private static MockLowLevelHttpResponse quota() {
            return json("{\"error\":{\"code\":403,\"message\":\"x\",\"errors\":[{\"reason\":\"quotaExceeded\"}]}}").setStatusCode(403);
        }
    }
}
