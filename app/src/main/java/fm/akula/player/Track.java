package fm.akula.player;

import android.net.Uri;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import java.util.Locale;

record Track(Uri uri, String title, String artist, String album, long duration) {
    MediaItem item() {
        return new MediaItem.Builder().setMediaId(uri.toString()).setUri(uri)
                .setMediaMetadata(new MediaMetadata.Builder().setTitle(title)
                        .setArtist(artist).setAlbumTitle(album).build()).build();
    }

    static String text(String value, String fallback) {
        return value == null || value.trim().isEmpty() || "<unknown>".equals(value) ? fallback : value;
    }

    static String time(long millis) {
        long seconds = Math.max(0, millis) / 1000;
        return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60);
    }
}
