package fm.akula.player;

import static org.junit.Assert.*;
import android.content.Context;
import android.database.sqlite.SQLiteConstraintException;
import androidx.test.platform.app.InstrumentationRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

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
            assertEquals("audio-high", DownloaderRuntime.run(ctx, work.toFile(), request));
        } finally { AudioDownload.clean(work); }
    }
    @Test public void audioImportsRequireHttpsAndRejectYouTubeAndEmbeddedCredentials() {
        assertEquals("media.example.org", AudioDownload.link("https://media.example.org/clip.mp4").getHost());
        for (String url : new String[]{"file:///music/song", "http://127.0.0.1/clip", "https://key@media.example.org/clip",
                "https://music.youtube.com/watch?v=abc12345_-X", "https://youtu.be/abc12345_-X",
                "https://r1.googlevideo.com/clip"}) {
            try { AudioDownload.link(url); fail("Unexpectedly accepted " + url); }
            catch (IllegalArgumentException expected) { assertNotNull(expected.getMessage()); }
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
        String item = "{\"id\":{\"videoId\":\"abc12345_-X\"},\"snippet\":{\"title\":\"A &amp; B\","
                + "\"channelTitle\":\"Studio\",\"thumbnails\":{\"medium\":{\"url\":\"%s\"},"
                + "\"default\":{\"url\":\"https://i.ytimg.com/default.jpg\"}}}}";
        List<YouTube.Video> rows = YouTube.parse("{\"items\":[" + String.format(item, "https://i.ytimg.com/medium.jpg")
                + "," + String.format(item, "https://i.ytimg.com.other.example/untrusted.jpg") + "]}");
        assertEquals("A & B", rows.get(0).title());
        assertEquals("https://i.ytimg.com/medium.jpg", rows.get(0).thumbnail());
        assertEquals("https://i.ytimg.com/default.jpg", rows.get(1).thumbnail());
        YouTube.Video pasted = YouTube.fromLink("https://youtu.be/abc12345_-X?si=example");
        assertNotNull(pasted);
        assertEquals("https://www.youtube.com/watch?v=abc12345_-X", rows.get(0).url());
        assertEquals(rows.get(0).url(), pasted.url());
        assertNull(YouTube.fromLink("https://youtube.com.example/watch?v=abc12345_-X"));
        assertNull(YouTube.fromLink("https://user@youtube.com/watch?v=abc12345_-X"));
        assertNull(YouTube.fromLink("https://youtube.com/watch?v=invalid"));
        assertTrue(YouTube.errorMessage(403, "{\"reason\":\"quotaExceeded\"}").contains("quota"));
    }
    @Test public void downloadSourceMustBeExplicitlyOfferedAndNotAPlaybackStream() {
        String desc = "Socials: https://other.example/\nDownload: https://r1.googlevideo.com/playback\n"
                + "Download the track: https://music.example/approved.m4a?token=public";
        assertEquals("https://music.example/approved.m4a?token=public", YouTube.creatorFile(desc).toString());
        assertNull(YouTube.creatorFile("Watch https://youtu.be/abc12345_-X and visit https://other.example/"));
        assertNull(YouTube.creatorFile("Download: https://youtu.be/abc12345_-X"));
        assertNull(YouTube.creatorFile("Download: https://example.org/social"));
    }
}
