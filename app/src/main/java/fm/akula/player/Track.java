package fm.akula.player;

import android.net.Uri;
import androidx.annotation.OptIn;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.util.UnstableApi;

record Track(Uri uri, String title, String artist, String album, long duration) {
    /** The player learns a song's length only when it opens the file, so each item brings its own for the sleep timer. */
    @OptIn(markerClass = UnstableApi.class)
    MediaItem item() {
        return new MediaItem.Builder().setMediaId(uri.toString()).setUri(uri)
                .setMediaMetadata(new MediaMetadata.Builder().setTitle(title).setArtist(artist).setAlbumTitle(album)
                        .setDurationMs(duration > 0 ? duration : null).build()).build();
    }

    static String text(String value, String fallback) {
        return value == null || value.trim().isEmpty() || "<unknown>".equals(value) ? fallback : value;
    }

    static String time(long millis) {
        long seconds = Math.max(0, millis) / 1000;
        return seconds / 60 + (seconds % 60 < 10 ? ":0" : ":") + seconds % 60;
    }
}
