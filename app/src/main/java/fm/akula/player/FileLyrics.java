package fm.akula.player;

import android.content.Context;
import android.net.Uri;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Metadata;
import androidx.media3.common.TrackGroup;
import androidx.media3.exoplayer.MetadataRetriever;
import androidx.media3.exoplayer.source.TrackGroupArray;
import androidx.media3.extractor.metadata.flac.VorbisComment;
import androidx.media3.extractor.metadata.id3.BinaryFrame;
import androidx.media3.extractor.metadata.id3.TextInformationFrame;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

final class FileLyrics {
    private static final int LIMIT = 128 * 1024;
    private FileLyrics() {}

    static String read(Context context, Uri uri) throws IOException, InterruptedException {
        if (!"content".equals(uri.getScheme())) throw new IOException("This is not a library file.");
        try (MetadataRetriever reader = new MetadataRetriever.Builder(context, MediaItem.fromUri(uri)).build()) {
            TrackGroupArray groups = reader.retrieveTrackGroups().get(10, TimeUnit.SECONDS);
            for (int i = 0; i < groups.length; i++) {
                TrackGroup group = groups.get(i);
                for (int j = 0; j < group.length; j++) {
                    Metadata metadata = group.getFormat(j).metadata;
                    if (metadata == null) continue;
                    for (int k = 0; k < metadata.length(); k++) {
                        Metadata.Entry entry = metadata.get(k);
                        String value = "";
                        if (entry instanceof VorbisComment tag && lyricKey(tag.key)) value = tag.value;
                        else if (entry instanceof BinaryFrame frame && ("USLT".equals(frame.id) || "ULT".equals(frame.id))) {
                            value = unsynced(frame.data);
                        } else if (entry instanceof TextInformationFrame frame && lyricKey(frame.description)) {
                            value = String.join("\n", frame.values);
                        }
                        if (value.length() > LIMIT) throw new IOException("The embedded lyrics are too long to display.");
                        value = value.replace("\u0000", "").trim();
                        if (!value.isEmpty()) return value;
                    }
                }
            }
            return "";
        } catch (ExecutionException | TimeoutException e) {
            throw new IOException("The audio file's lyrics tags could not be read.", e);
        }
    }

    private static boolean lyricKey(String key) {
        return "LYRICS".equalsIgnoreCase(key) || "UNSYNCEDLYRICS".equalsIgnoreCase(key)
                || "UNSYNCED LYRICS".equalsIgnoreCase(key);
    }
    static String unsynced(byte[] frame) throws IOException {
        if (frame.length < 5) return "";
        if (frame.length > 4 * LIMIT) throw new IOException("The embedded lyrics frame is too large.");
        int encoding = frame[0] & 0xff;
        if (encoding > 3) return "";
        int step = encoding == 1 || encoding == 2 ? 2 : 1;
        // USLT starts with an encoding, a three-byte language and a terminated description.
        for (int i = 4; i + step <= frame.length; i += step) {
            if (frame[i] != 0 || (step == 2 && frame[i + 1] != 0)) continue;
            int start = i + step;
            Charset charset = switch (encoding) {
                case 0 -> StandardCharsets.ISO_8859_1;
                case 2 -> StandardCharsets.UTF_16BE;
                case 3 -> StandardCharsets.UTF_8;
                default -> {
                    if (start + 1 < frame.length && ((frame[start] == -1 && frame[start + 1] == -2)
                            || (frame[start] == -2 && frame[start + 1] == -1))) yield StandardCharsets.UTF_16;
                    yield frame[4] == -1 && frame.length > 5 && frame[5] == -2 ? StandardCharsets.UTF_16LE : StandardCharsets.UTF_16BE;
                }
            };
            return new String(frame, start, frame.length - start, charset);
        }
        return "";
    }
}
