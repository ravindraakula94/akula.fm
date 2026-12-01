package fm.akula.player;

import static org.junit.Assert.*;
import android.app.Instrumentation;
import android.content.ContentUris;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.SystemClock;
import android.provider.MediaStore;
import androidx.media3.common.MediaItem;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/** Embeds covers in real audio files, then checks Android's reader, Media3 and the encoded audio. */
public class CoverTagsTest {
    private final Instrumentation instr = InstrumentationRegistry.getInstrumentation();
    private final Context ctx = instr.getTargetContext();
    // Random pixels keep the large JPEG big enough to span several Ogg pages.
    private final byte[] large = jpeg(480, 480, true), small = jpeg(64, 48, false);
    private File work;

    @Before public void setUp() throws Exception {
        work = Files.createTempDirectory(ctx.getCacheDir().toPath(), "cover-tags-").toFile();
    }
    @After public void tearDown() throws Exception { AudioDownload.clean(work.toPath()); }

    @Test public void opusKeepsItsAudioAndTags() throws Exception {
        File opus = tagged("tagged.opus", "silence.opus");
        assertEmbeds(opus);
        assertEquals("Akula", tags(opus).title());
    }
    @Test public void vorbisKeepsItsAudio() throws Exception {
        File vorbis = vorbis();
        Assume.assumeNotNull(vorbis);
        assertEmbeds(vorbis);
    }
    @Test public void mp4WithTheMovieBoxAtTheEnd() throws Exception {
        byte[] m4a = bytes(asset("pulse.m4a"));
        int moov = box(m4a, 0, m4a.length, "moov"), udta = child(m4a, moov, 0, "udta"), meta = child(m4a, udta, 0, "meta"),
                ilst = child(m4a, meta, 4, "ilst");
        assertTrue(box(m4a, 0, m4a.length, "mdat") < moov);
        assertEmbeds(file("end.m4a", m4a));
        assertEmbeds(file("no-udta.m4a", cut(m4a, udta, size(m4a, udta), moov)));
        assertEmbeds(file("no-meta.m4a", cut(m4a, meta, size(m4a, meta), moov, udta)));
        assertEmbeds(file("no-ilst.m4a", cut(m4a, ilst, size(m4a, ilst), moov, udta, meta)));
    }
    @Test public void faststartMp4MovesItsChunkOffsets() throws Exception {
        File fast = tagged("fast.m4a", "pulse.m4a", "-movflags", "+faststart");
        byte[] data = bytes(fast);
        assertTrue(box(data, 0, data.length, "moov") < box(data, 0, data.length, "mdat"));
        assertEmbeds(fast);
        assertEquals("Akula", tags(fast).title());
    }
    @Test public void flacKeepsItsAudioAndTags() throws Exception {
        assertEmbeds(asset("pulse.flac"));
        File flac = tagged("tagged.flac", "pulse.flac", "-metadata", "METADATA_BLOCK_PICTURE=" + Base64.getEncoder().encodeToString(picture(small)));
        assertArrayEquals("Expected a cover in the Vorbis comments", small, tags(flac).picture());
        assertEmbeds(flac);
        assertEquals("Akula", tags(flac).title());
    }
    @Test public void mp3KeepsItsAudioAndTags() throws Exception {
        File v23 = asset("pulse.mp3"), v24 = tagged("tagged.mp3", "pulse.mp3");
        assertEquals(3, bytes(v23)[3]);
        assertEquals(4, bytes(v24)[3]);
        assertEmbeds(v23);
        assertEmbeds(v24);
        assertEquals("Akula", tags(v24).title());
    }
    @Test public void aNewCoverReplacesTheOldOne() throws Exception {
        byte[] m4a = bytes(asset("pulse.m4a"));
        int moov = box(m4a, 0, m4a.length, "moov"), udta = child(m4a, moov, 0, "udta");
        List<File> files = new ArrayList<>(Arrays.asList(tagged("tagged.opus", "silence.opus"),
                tagged("fast.m4a", "pulse.m4a", "-movflags", "+faststart"), file("no-udta.m4a", cut(m4a, udta, size(m4a, udta), moov)),
                tagged("tagged.flac", "pulse.flac"), asset("pulse.mp3"), tagged("tagged.mp3", "pulse.mp3")));
        File vorbis = vorbis();
        if (vorbis != null) files.add(vorbis);
        for (File file : files) {
            File direct = new File(work, "direct-" + file.getName());
            assertTrue(CoverTags.write(file, direct, small, 64, 48));
            assertTrue(CoverTags.embed(file, large, 480, 480));
            assertTrue(CoverTags.embed(file, small, 64, 48));
            assertArrayEquals(file.getName(), bytes(direct), bytes(file));
            assertArrayEquals(file.getName(), small, tags(file).picture());
        }
    }
    @Test public void otherLayoutsAreLeftUntouched() throws Exception {
        byte[] opus = bytes(asset("silence.opus")), m4a = bytes(asset("pulse.m4a")), noise = new byte[4096], checksum = opus.clone();
        byte[] mp3 = bytes(asset("pulse.mp3")), flac = bytes(asset("pulse.flac")), aac = bytes(asset("pulse.aac"));
        new Random(7).nextBytes(noise);
        checksum[checksum.length - 1] ^= 1;
        int moov = box(m4a, 0, m4a.length, "moov"), udta = child(m4a, moov, 0, "udta"), meta = child(m4a, udta, 0, "meta");
        int id3 = 10 + (mp3[6] << 21 | mp3[7] << 14 | mp3[8] << 7 | mp3[9]);
        byte[] v22 = mp3.clone(), unsynchronised = mp3.clone(), extended = mp3.clone();
        v22[3] = 2;
        unsynchronised[5] = (byte) 0x80;
        extended[5] = 0x40;
        List<File> files = new ArrayList<>();
        for (String name : new String[]{"pulse.wav", "pulse.aac"}) files.add(asset(name));
        files.add(ffmpeg("fragmented.m4a", "-i", asset("pulse.m4a").getPath(), "-map", "0:a:0", "-c:a", "copy",
                "-movflags", "+frag_keyframe+empty_moov"));
        files.add(file("quicktime-meta.m4a", cut(m4a, meta + 8, 4, moov, udta, meta)));
        files.add(file("truncated.opus", Arrays.copyOf(opus, opus.length - 40)));
        files.add(file("checksum.opus", checksum));
        files.add(file("id3v22.mp3", v22));
        files.add(file("unsynchronised.mp3", unsynchronised));
        files.add(file("extended.mp3", extended));
        files.add(file("untagged.mp3", Arrays.copyOfRange(mp3, id3, mp3.length)));
        files.add(file("id3.aac", ByteBuffer.allocate(id3 + aac.length).put(mp3, 0, id3).put(aac).array()));
        files.add(file("id3.flac", ByteBuffer.allocate(id3 + flac.length).put(mp3, 0, id3).put(flac).array()));
        files.add(file("truncated.flac", Arrays.copyOf(flac, 60)));
        files.add(file("noise.m4a", noise));
        files.add(file("empty.opus", new byte[0]));
        for (File file : files) {
            byte[] before = bytes(file);
            assertFalse(file.getName(), CoverTags.embed(file, small, 64, 48));
            assertArrayEquals(file.getName(), before, bytes(file));
            assertFalse(new File(file.getPath() + ".cover").exists());
        }
    }

    /** Embeds the large cover and checks that only the cover changed. */
    private void assertEmbeds(File file) throws Exception {
        Tags before = tags(file);
        byte[] audio = samples(file);
        assertTrue(file.getName(), CoverTags.embed(file, large, 480, 480));
        assertFalse(new File(file.getPath() + ".cover").exists());
        Tags after = tags(file);
        assertArrayEquals(file.getName(), large, after.picture());
        assertEquals(file.getName(), before.duration(), after.duration());
        assertEquals(file.getName(), before.title(), after.title());
        assertArrayEquals("Encoded audio changed in " + file.getName(), audio, samples(file));
        assertPlays(file);
    }
    private void assertPlays(File file) throws Exception {
        ExoPlayer player = onMain(() -> new ExoPlayer.Builder(ctx).build());
        try {
            onMain(() -> {
                player.setVolume(0);
                player.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)));
                player.prepare();
                player.play();
                return null;
            });
            long end = SystemClock.elapsedRealtime() + 15_000;
            while (!onMain(() -> {
                if (player.getPlayerError() != null) throw new AssertionError(file.getName(), player.getPlayerError());
                return player.getAudioDecoderCounters() != null && player.getAudioDecoderCounters().renderedOutputBufferCount > 0
                        && player.getCurrentPosition() > 100;
            })) {
                assertTrue("No decoded output from " + file.getName(), SystemClock.elapsedRealtime() < end);
                SystemClock.sleep(80);
            }
            assertArrayEquals("Media3 artwork of " + file.getName(), large, onMain(() -> player.getMediaMetadata().artworkData));
        } finally { onMain(() -> { player.release(); return null; }); }
    }
    private <T> T onMain(Callable<T> work) throws Exception {
        FutureTask<T> result = new FutureTask<>(work);
        instr.runOnMainSync(result);
        return result.get();
    }

    private record Tags(String duration, String title, byte[] picture) {}
    private static Tags tags(File file) throws Exception {
        try (MediaMetadataRetriever metadata = new MediaMetadataRetriever()) {
            metadata.setDataSource(file.getAbsolutePath());
            return new Tags(metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION),
                    metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE), metadata.getEmbeddedPicture());
        }
    }
    /** A digest of the codec setup and every encoded packet with its time and flags. */
    private static byte[] samples(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        MediaExtractor stream = new MediaExtractor();
        try {
            stream.setDataSource(file.getAbsolutePath());
            assertEquals(1, stream.getTrackCount());
            MediaFormat format = stream.getTrackFormat(0);
            digest.update(format.getString(MediaFormat.KEY_MIME).getBytes(StandardCharsets.UTF_8));
            for (String key : new String[]{"csd-0", "csd-1", "csd-2"}) if (format.containsKey(key)) digest.update(format.getByteBuffer(key));
            stream.selectTrack(0);
            int packets = 0;
            while (stream.getSampleSize() >= 0) {
                ByteBuffer packet = ByteBuffer.allocate(Math.toIntExact(stream.getSampleSize()));
                assertEquals(packet.capacity(), stream.readSampleData(packet, 0));
                digest.update(packet.array());
                digest.update(ByteBuffer.allocate(12).putLong(stream.getSampleTime()).putInt(stream.getSampleFlags()).array());
                packets++;
                if (!stream.advance()) break;
            }
            assertTrue("No encoded packets in " + file.getName(), packets > 10);
            return digest.digest();
        } finally { stream.release(); }
    }

    /** A system Ogg Vorbis ringtone, where the device has one. */
    private File vorbis() throws Exception {
        Uri base = MediaStore.Audio.Media.INTERNAL_CONTENT_URI;
        try (Cursor c = ctx.getContentResolver().query(base, new String[]{"_id"}, "mime_type=? AND duration>1000",
                new String[]{"audio/ogg"}, null)) {
            assertNotNull(c);
            while (c.moveToNext()) {
                File copy = new File(work, "ringtone-" + c.getLong(0) + ".ogg");
                try (InputStream in = ctx.getContentResolver().openInputStream(ContentUris.withAppendedId(base, c.getLong(0)))) {
                    if (in == null) continue;
                    Files.copy(in, copy.toPath());
                }
                byte[] data = bytes(copy);
                if (new String(data, 0, Math.min(128, data.length), StandardCharsets.ISO_8859_1).contains("\u0001vorbis")) return copy;
            }
        }
        return null;
    }
    /** Copies a bundled clip with a title tag added. */
    private File tagged(String name, String asset, String... options) throws Exception {
        List<String> args = new ArrayList<>(Arrays.asList("-i", asset(asset).getPath(), "-map", "0:a:0", "-c:a", "copy",
                "-metadata", "title=Akula"));
        args.addAll(Arrays.asList(options));
        return ffmpeg(name, args.toArray(new String[0]));
    }
    private File ffmpeg(String name, String... args) throws Exception {
        File out = new File(work, name), log = new File(work, name + ".log");
        List<String> command = new ArrayList<>(Arrays.asList(
                new File(ctx.getApplicationInfo().nativeLibraryDir, "libffmpeg.so").getAbsolutePath(), "-nostdin", "-loglevel", "error", "-y"));
        command.addAll(Arrays.asList(args));
        command.add(out.getAbsolutePath());
        Process process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log).start();
        try {
            assertTrue("Timed out preparing " + name, process.waitFor(20, TimeUnit.SECONDS));
            assertEquals(new String(Files.readAllBytes(log.toPath()), StandardCharsets.UTF_8), 0, process.exitValue());
        } finally { process.destroy(); }
        return out;
    }
    private File asset(String name) throws Exception {
        File file = new File(work, name);
        try (InputStream in = instr.getContext().getAssets().open("audio/" + name)) {
            Files.copy(in, file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
        return file;
    }
    private File file(String name, byte[] data) throws Exception {
        File file = new File(work, name);
        Files.write(file.toPath(), data);
        return file;
    }
    private static byte[] bytes(File file) throws Exception { return Files.readAllBytes(file.toPath()); }
    /** A FLAC picture block for a 64x48 front cover, as Vorbis comments carry it. */
    private static byte[] picture(byte[] jpeg) {
        byte[] mime = "image/jpeg".getBytes(StandardCharsets.US_ASCII);
        return ByteBuffer.allocate(32 + mime.length + jpeg.length).putInt(3).putInt(mime.length).put(mime).putInt(0)
                .putInt(64).putInt(48).putInt(24).putInt(0).putInt(jpeg.length).put(jpeg).array();
    }
    private static byte[] jpeg(int width, int height, boolean noise) {
        Bitmap image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        int[] pixels = new int[width * height];
        Random random = new Random(width);
        for (int i = 0; i < pixels.length; i++) pixels[i] = noise ? 0xff000000 | random.nextInt(0x1000000) : 0xffc81e5a;
        image.setPixels(pixels, 0, width, 0, 0, width, height);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertTrue(image.compress(Bitmap.CompressFormat.JPEG, 90, out));
        image.recycle();
        return out.toByteArray();
    }

    /** Offset of the first box of {@code type} among the boxes that fill [from, to). */
    private static int box(byte[] data, int from, int to, String type) {
        for (int at = from; at <= to - 8; at += size(data, at)) {
            if (new String(data, at + 4, 4, StandardCharsets.ISO_8859_1).equals(type)) return at;
            if (size(data, at) < 8) break;
        }
        throw new AssertionError("No " + type + " box");
    }
    private static int child(byte[] data, int parent, int skip, String type) {
        return box(data, parent + 8 + skip, parent + size(data, parent), type);
    }
    private static int size(byte[] data, int box) { return ByteBuffer.wrap(data).getInt(box); }
    /** Removes bytes and shrinks the 32-bit sizes of the boxes that held them. */
    private static byte[] cut(byte[] data, int from, int length, int... parents) {
        ByteBuffer out = ByteBuffer.allocate(data.length - length).put(data, 0, from).put(data, from + length, data.length - from - length);
        for (int parent : parents) out.putInt(parent, out.getInt(parent) - length);
        return out.array();
    }
}
