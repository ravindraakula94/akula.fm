package fm.akula.player;

import android.content.Context;
import android.net.Uri;
import androidx.annotation.OptIn;
import androidx.media3.common.MediaItem;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.TransferListener;
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.source.MediaPeriod;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.WrappingMediaSource;
import androidx.media3.exoplayer.upstream.Allocator;
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.HashMap;
import java.util.Map;

/** Shared by the service and Discover preview. A queue entry alone doesn't mean the file is open. */
final class PlaybackFiles {
    static final PlaybackFiles LIVE = new PlaybackFiles(PendingCovers::retry);
    private final Runnable changed;
    private final Map<Uri, Integer> readers = new HashMap<>();
    private Map<Uri, Uri> aliases = new HashMap<>();
    private boolean known;
    private Uri current, preview, writing;

    PlaybackFiles(Runnable changed) { this.changed = changed; }

    void library(Library.Scan scan) {
        Map<Uri, Uri> next = new HashMap<>();
        scan.byUri().forEach((id, track) -> {
            if (!id.equals(track.uri().toString())) next.put(Uri.parse(id), track.uri());
        });
        synchronized (this) { aliases = next; }
    }

    synchronized void current(Uri uri) {
        known = true;
        current = uri;
        changed.run();
    }

    synchronized void preview(Uri uri) {
        preview = uri;
        changed.run();
    }

    private boolean same(Uri a, Uri b) {
        return a != null && aliases.getOrDefault(a, a).equals(aliases.getOrDefault(b, b));
    }

    private boolean busy(Uri uri) {
        if (same(current, uri) || same(preview, uri)) return true;
        for (Uri reader : readers.keySet()) if (same(reader, uri)) return true;
        return false;
    }

    synchronized boolean idle(Uri uri) { return known && !busy(uri); }

    // Called immediately before opening "wt". The caller has already established player state.
    synchronized boolean beginWrite(Uri uri) {
        if (writing != null || busy(uri)) return false;
        writing = uri;
        return true;
    }

    synchronized void endWrite() {
        writing = null;
        notifyAll();
    }

    synchronized void retain(Uri uri) { readers.merge(uri, 1, Integer::sum); }

    synchronized void release(Uri uri) {
        if (readers.compute(uri, (key, n) -> n == 1 ? null : n - 1) == null) changed.run();
    }

    // Only a loader opening this very song can wait for an already committed write, never the player thread.
    private synchronized void opening(Uri uri) throws InterruptedIOException {
        while (same(writing, uri)) {
            try { wait(); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new InterruptedIOException(); }
        }
        retain(uri);
    }

    @OptIn(markerClass = UnstableApi.class)
    MediaSource.Factory sources(Context ctx) {
        DefaultDataSource.Factory data = new DefaultDataSource.Factory(ctx);
        DefaultMediaSourceFactory sources = new DefaultMediaSourceFactory(() -> new DataSource() {
            final DataSource source = data.createDataSource();
            Uri open;
            @Override public void addTransferListener(TransferListener listener) { source.addTransferListener(listener); }
            @Override public Uri getUri() { return source.getUri(); }
            @Override public int read(byte[] buffer, int offset, int length) throws IOException {
                return source.read(buffer, offset, length);
            }
            @Override public long open(DataSpec spec) throws IOException {
                opening(spec.uri);
                open = spec.uri;
                return source.open(spec);
            }
            @Override public void close() throws IOException {
                try { source.close(); }
                finally {
                    if (open != null) release(open);
                    open = null;
                }
            }
        });
        return new MediaSource.Factory() {
            @Override public int[] getSupportedTypes() { return sources.getSupportedTypes(); }
            @Override public MediaSource.Factory setDrmSessionManagerProvider(DrmSessionManagerProvider provider) {
                sources.setDrmSessionManagerProvider(provider);
                return this;
            }
            @Override public MediaSource.Factory setLoadErrorHandlingPolicy(LoadErrorHandlingPolicy policy) {
                sources.setLoadErrorHandlingPolicy(policy);
                return this;
            }
            @Override public MediaSource createMediaSource(MediaItem item) {
                Uri uri = item.localConfiguration.uri;
                // A fully buffered period can reopen on seek; a cancelled loader can outlive its period.
                return new WrappingMediaSource(sources.createMediaSource(item)) {
                    @Override public MediaPeriod createPeriod(MediaPeriodId id, Allocator allocator, long startUs) {
                        retain(uri);
                        try { return super.createPeriod(id, allocator, startUs); }
                        catch (RuntimeException e) { release(uri); throw e; }
                    }
                    @Override public void releasePeriod(MediaPeriod period) {
                        super.releasePeriod(period);
                        release(uri);
                    }
                };
            }
        };
    }
}
