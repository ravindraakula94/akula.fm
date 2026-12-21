package fm.akula.player;

import android.net.Uri;
import android.util.Log;
import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.BaseDataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;
import androidx.media3.extractor.DefaultExtractorsFactory;
import androidx.media3.extractor.mkv.MatroskaExtractor;
import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.RandomAccessFile;
import java.util.function.Consumer;

/** Keeps the original bytes readable across yt-dlp's rename, remux and artwork replacement. */
@OptIn(markerClass = UnstableApi.class)
final class PreviewStream implements AutoCloseable {
    private final Consumer<PreviewStream> ready;
    private RandomAccessFile input;
    private Uri uri;
    private boolean finished;

    PreviewStream(Consumer<PreviewStream> ready) { this.ready = ready; }

    Uri uri() { return uri; }

    void progress(File work) {
        if (input == null) {
            // A fast transfer may have renamed the part by the first progress callback.
            File[] parts = work.listFiles((dir, name) -> name.endsWith(".webm.part") || name.endsWith(".m4a.part")
                    || name.endsWith(".webm") || name.endsWith(".m4a"));
            if (parts != null && parts.length == 1 && parts[0].length() > 0) attach(parts[0]);
        }
        synchronized (this) { notifyAll(); }
    }

    void finish(File audio) {
        synchronized (this) {
            finished = true;
            notifyAll();
        }
        if (input == null) attach(audio);
    }

    private void attach(File file) {
        try {
            input = new RandomAccessFile(file, "r");
        } catch (IOException e) {
            // A short download can be renamed between the progress report and open.
            Log.d("AkulaDownload", "Preview will use the prepared audio", e);
            return;
        }
        uri = Uri.fromFile(file);
        ready.accept(this);
    }

    ProgressiveMediaSource source() {
        // Do not jump to a WebM index at the end of a still-growing file.
        DefaultExtractorsFactory extractors = new DefaultExtractorsFactory()
                .setMatroskaExtractorFlags(MatroskaExtractor.FLAG_DISABLE_SEEK_FOR_CUES);
        return new ProgressiveMediaSource.Factory(Reader::new, extractors)
                .createMediaSource(MediaItem.fromUri(uri));
    }

    private synchronized int read(long position, byte[] buffer, int offset, int length) throws IOException {
        while (input != null) {
            input.seek(position);
            int count = input.read(buffer, offset, length);
            if (count >= 0 || finished) return count;
            // EOF is temporary until the producer finishes. Media3 interrupts waits on seek/release.
            try { wait(); }
            catch (InterruptedException e) { throw new InterruptedIOException("Preview read cancelled."); }
        }
        throw new IOException("Preview closed.");
    }

    @Override public synchronized void close() {
        if (input == null) return;
        try { input.close(); }
        catch (IOException e) { Log.w("AkulaDownload", "Could not close preview", e); }
        input = null;
        notifyAll();
    }

    private final class Reader extends BaseDataSource {
        private long position, remaining;
        private boolean opened;

        Reader() { super(false); }

        @Override public long open(DataSpec spec) throws IOException {
            transferInitializing(spec);
            position = spec.position;
            remaining = spec.length;
            synchronized (PreviewStream.this) {
                if (input == null) throw new IOException("Preview closed.");
                if (finished && remaining == C.LENGTH_UNSET) remaining = Math.max(0, input.length() - position);
            }
            opened = true;
            transferStarted(spec);
            return remaining;
        }

        @Override public Uri getUri() { return opened ? uri : null; }

        @Override public int read(byte[] buffer, int offset, int length) throws IOException {
            if (length == 0) return 0;
            if (remaining == 0) return C.RESULT_END_OF_INPUT;
            if (remaining != C.LENGTH_UNSET) length = (int) Math.min(remaining, length);
            int count = PreviewStream.this.read(position, buffer, offset, length);
            if (count > 0) {
                position += count;
                if (remaining != C.LENGTH_UNSET) remaining -= count;
                bytesTransferred(count);
            }
            return count;
        }

        @Override public void close() {
            if (opened) {
                opened = false;
                transferEnded();
            }
        }
    }
}
