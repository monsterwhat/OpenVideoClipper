package com.openvideoclipper.service;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class YtDlpImportServiceTest {

    @Test
    void assetNameMapping() {
        String asset = YtDlpImportService.ytdlpAsset();
        assertNotNull(asset);
        assertTrue(asset.startsWith("yt-dlp"), asset);
        assertTrue(List.of("yt-dlp.exe", "yt-dlp_macos", "yt-dlp_linux", "yt-dlp_linux_aarch64").contains(asset), asset);
    }

    @Test
    void formatArgsByQuality() {
        List<String> q720 = YtDlpImportService.formatArgs("720");
        assertTrue(q720.contains("res:720,vcodec:avc1,acodec:m4a"));
        assertTrue(q720.contains("bv*[height<=720]+ba/b[height<=720]/bv*+ba/b"));
        List<String> q1080 = YtDlpImportService.formatArgs("1080");
        assertTrue(q1080.contains("res:1080,vcodec:avc1,acodec:m4a"));
        List<String> best = YtDlpImportService.formatArgs("best");
        assertTrue(best.contains("res,fps,vcodec:avc1,acodec:m4a"));
        assertTrue(best.contains("bv*+ba/b"));
        // unknown quality defaults to 1080
        assertEquals(q1080, YtDlpImportService.formatArgs("weird"));
    }

    @Test
    void friendlyErrors() {
        assertTrue(YtDlpImportService.friendlyError("ERROR: Sign in to confirm you're not a bot").contains("bot"));
        assertTrue(YtDlpImportService.friendlyError("ERROR: Private video. Sign in if you've been granted access").contains("private"));
        assertTrue(YtDlpImportService.friendlyError("ERROR: Unsupported URL: https://example.com").contains("supported video page"));
        assertEquals("The download failed.", YtDlpImportService.friendlyError(""));
        assertEquals("some other error", YtDlpImportService.friendlyError("some other error"));
    }

    @Test
    void rejectsBadUrl() {
        YtDlpImportService svc = new YtDlpImportService();
        assertThrows(IllegalArgumentException.class, () -> svc.startImport("ftp://nope", "1080"));
        assertThrows(IllegalArgumentException.class, () -> svc.startImport("not a url", "1080"));
    }
}
