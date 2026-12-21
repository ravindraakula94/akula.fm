package fm.akula.player;

import static org.junit.Assert.*;
import android.content.Context;
import android.content.ContextWrapper;
import android.database.sqlite.SQLiteConstraintException;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

public class DataTest {
    @Test public void embeddedRuntimeSelectsHighestQualityAudioOnlyStream() throws Exception {
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Path work = Files.createTempDirectory(ctx.getCacheDir().toPath(), "formats-");
        Path info = work.resolve("formats.json");
        try {
            String fixture = """
                    {"id":"fixture","title":"Fixture","extractor":"generic","extractor_key":"Generic",
                     "webpage_url":"https://example.invalid/video","formats":[
                      {"format_id":"muxed","url":"https://example.invalid/video.mp4","ext":"mp4","vcodec":"h264","acodec":"aac","abr":320},
                      {"format_id":"audio-low","url":"https://example.invalid/low.m4a","ext":"m4a","vcodec":"none","acodec":"aac","abr":64},
                      {"format_id":"audio-high","url":"https://example.invalid/high.m4a","ext":"m4a","vcodec":"none","acodec":"aac","abr":192}]}
                    """;
            Files.write(info, fixture.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            List<String> request = new ArrayList<>(AudioDownload.audioOptions());
            request.addAll(Arrays.asList("--simulate", "--print", "format_id", "--load-info-json", info.toString()));
            Path code = Files.createDirectory(work.resolve("code"));
            Context isolated = new ContextWrapper(ctx) {
                @Override public File getCodeCacheDir() { return code.toFile(); }
            };
            assertEquals("audio-high", DownloaderRuntime.run(isolated, work.toFile(), request));
            try (var cache = Files.walk(code)) {
                List<String> names = cache.map(path -> path.getFileName().toString()).collect(Collectors.toList());
                assertTrue("Expected reusable yt-dlp bytecode", names.stream().anyMatch(name ->
                        name.startsWith("YoutubeDL.") && name.endsWith(".pyc")));
                assertFalse("Transfer state leaked into the code cache", names.stream().anyMatch(
                        Arrays.asList("roots.pem", "stdout", "stderr", "formats.json")::contains));
            }
        } finally { AudioDownload.clean(work); }
    }
    @Test public void discoverRejectsPastedLinksButSearchesNamesWithDotsAndSlashes() {
        for (String link : new String[]{"https://www.youtube.com/watch?v=abc12345_-X", "HTTPS://media.example.org/clip.mp4",
                "file:///music/song", "www.youtube.com/watch?v=abc12345_-X", "youtu.be/abc12345_-X",
                "m.youtube.com/watch?v=abc12345_-X", " music.youtube.com/playlist?list=x ", "youtube.com"}) {
            assertTrue(link, DiscoverPage.looksLikeLink(link));
        }
        for (String search : new String[]{"will.i.am", "AC/DC Back in Black", "Mr. Brightside", "youtube.com rewind",
                "Panic! at the Disco"}) {
            assertFalse(search, DiscoverPage.looksLikeLink(search));
        }
    }
    @Test public void playlistOrderAndMembershipSurviveReopen() {
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String file = "test-" + UUID.randomUUID() + ".db";
        try {
            long id;
            try (Playlists db = new Playlists(ctx, file)) {
                id = db.create("  Trip  ");
                db.add(id, "a"); db.add(id, "b"); db.add(id, "c");
                try { db.add(id, "a"); fail("duplicate song accepted"); } catch (SQLiteConstraintException expected) {}
                db.remove(id, "a"); db.move(id, "c", -1); db.add(id, "d");
            }
            try (Playlists db = new Playlists(ctx, file)) {
                assertEquals(Arrays.asList("c","b","d"), db.songs(id));
                assertEquals("Trip", db.all().get(0).name());
                assertEquals(3, db.all().get(0).count());
                db.delete(id);
                assertTrue(db.songs(id).isEmpty());
            }
        } finally { ctx.deleteDatabase(file); }
    }
    @Test public void discoveryUsesReturnedThumbnailsAndCanonicalVideoUrls() throws Exception {
        String payload = """
                {
                  "estimatedResults": "4",
                  "contents": {
                    "twoColumnSearchResultsRenderer": {
                      "primaryContents": {
                        "sectionListRenderer": {
                          "contents": [{
                            "itemSectionRenderer": {
                              "contents": [
                                {"adSlotRenderer": {"videoRenderer": {"videoId": "AdSkip12345", "title": {"simpleText": "Promoted"}}}},
                                {"videoRenderer": {
                                  "videoId": "abc12345_-X",
                                  "title": {"runs": [{"text": "A & B"}]},
                                  "ownerText": {"runs": [{"text": "Studio"}]},
                                  "lengthText": {"simpleText": "3:45"},
                                  "shortViewCountText": {"simpleText": "1.2M views"},
                                  "thumbnail": {"thumbnails": [
                                    {"url": "https://i.ytimg.com/small.jpg", "width": 168},
                                    {"url": "https://i.ytimg.com/medium.jpg", "width": 360},
                                    {"url": "https://i.ytimg.com/large.jpg", "width": 720}
                                  ]}
                                }},
                                {"videoRenderer": {
                                  "videoId": "abc12345_-X",
                                  "title": {"simpleText": "Duplicate entry"},
                                  "ownerText": {"simpleText": "Studio"}
                                }},
                                {"videoRenderer": {
                                  "videoId": "def67890_-Y",
                                  "title": {"simpleText": "Second"},
                                  "longBylineText": {"runs": [{"text": "Label"}]},
                                  "lengthText": {"simpleText": "LIVE"},
                                  "viewCountText": {"runs": [{"text": "812"}, {"text": " watching"}]},
                                  "thumbnail": {"thumbnails": [
                                    {"url": "https://i.ytimg.com.other.example/untrusted.jpg", "width": 360},
                                    {"url": "//i.ytimg.com/default.jpg", "width": 120}
                                  ]}
                                }},
                                {"lockupViewModel": {
                                  "contentId": "PL123456789",
                                  "contentType": "LOCKUP_CONTENT_TYPE_PLAYLIST",
                                  "metadata": {"lockupMetadataViewModel": {"title": {"content": "Skip playlist"}}}
                                }},
                                {"lockupViewModel": {
                                  "contentId": "ghi11223_-Z",
                                  "contentType": "LOCKUP_CONTENT_TYPE_VIDEO",
                                  "metadata": {"lockupMetadataViewModel": {
                                    "title": {"content": "Lockup Track"},
                                    "metadata": {"contentMetadataViewModel": {"metadataRows": [
                                      {"metadataParts": [{"text": {"content": "Artist Channel"}}]},
                                      {"metadataParts": [{"text": {"content": "4.1M views"}}, {"text": {"content": "2 years ago"}}]}
                                    ]}}
                                  }},
                                  "contentImage": {"thumbnailViewModel": {
                                    "image": {"sources": [{"url": "https://i.ytimg.com.other.example/bad.jpg", "width": 360}]},
                                    "overlays": [{"thumbnailOverlayBadgeViewModel": {"thumbnailBadges": [
                                      {"thumbnailBadgeViewModel": {"text": "4K"}},
                                      {"thumbnailBadgeViewModel": {"text": "12:03"}}
                                    ]}}]
                                  }}
                                }}
                              ]
                            }
                          }]
                        }
                      }
                    }
                  }
                }
                """;
        List<YouTube.Video> rows = YouTube.parse(payload);
        assertEquals(3, rows.size());
        assertEquals("A & B", rows.get(0).title());
        assertEquals("Studio", rows.get(0).channel());
        assertEquals("https://i.ytimg.com/medium.jpg", rows.get(0).thumbnail());
        assertEquals("https://i.ytimg.com/default.jpg", rows.get(1).thumbnail());
        assertEquals("Lockup Track", rows.get(2).title());
        assertEquals("Artist Channel", rows.get(2).channel());
        assertEquals("https://i.ytimg.com/vi/ghi11223_-Z/mqdefault.jpg", rows.get(2).thumbnail());
        assertEquals("3:45", rows.get(0).length());
        assertEquals("1.2M views", rows.get(0).views());
        assertEquals("", rows.get(1).length());
        assertEquals("812 watching", rows.get(1).views());
        assertEquals("12:03", rows.get(2).length());
        assertEquals("4.1M views", rows.get(2).views());
        assertEquals("https://www.youtube.com/watch?v=abc12345_-X", rows.get(0).url());
        assertTrue(YouTube.errorMessage(429, "").contains("rate-limiting"));
    }
    @Test public void discoveryExtractsInitialDataAndFallsBackWhenInnerTubeFails() throws Exception {
        String data = "{\"contents\":{\"videoRenderer\":{\"videoId\":\"abc12345_-X\","
                + "\"title\":{\"simpleText\":\"Song {Live} \\\"Cut\\\"\"},\"ownerText\":{\"simpleText\":\"Band\"}}}}";
        assertEquals(data, YouTube.extractInitialData("<script>var ytInitialData = " + data + ";</script>"));
        assertEquals(data, YouTube.extractInitialData("<script>window[\"ytInitialData\"]=" + data + ";</script>"));
        String escaped = data.replace("\\", "\\\\").replace("'", "\\'");
        assertEquals(data, YouTube.extractInitialData("<script>var ytInitialData = JSON.parse('" + escaped + "');</script>"));

        AtomicInteger fallbackCalls = new AtomicInteger();
        YouTube primaryOk = new YouTube() {
            @Override String postInnerTube(String query) { return data; }
            @Override String fetchResultsPage(String query) { fallbackCalls.incrementAndGet(); return ""; }
        };
        assertEquals(1, primaryOk.search("live").size());
        assertEquals(0, fallbackCalls.get());

        YouTube confirmedEmpty = new YouTube() {
            @Override String postInnerTube(String query) { return "{\"estimatedResults\":\"0\",\"contents\":{}}"; }
            @Override String fetchResultsPage(String query) { fallbackCalls.incrementAndGet(); return ""; }
        };
        assertTrue(confirmedEmpty.search("zzzzzz").isEmpty());
        assertEquals(0, fallbackCalls.get());

        YouTube fallbackOnError = new YouTube() {
            @Override String postInnerTube(String query) throws IOException { throw new IOException("HTTP 400"); }
            @Override String fetchResultsPage(String query) {
                fallbackCalls.incrementAndGet();
                return "<html><script>var ytInitialData = " + data + ";</script></html>";
            }
        };
        List<YouTube.Video> recovered = fallbackOnError.search("live");
        assertEquals(1, fallbackCalls.get());
        assertEquals(1, recovered.size());
        assertEquals("Song {Live} \"Cut\"", recovered.get(0).title());
        assertEquals("Band", recovered.get(0).channel());
    }
}
