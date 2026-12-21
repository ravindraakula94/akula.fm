package fm.akula.player;

import android.content.Context;
import android.os.storage.StorageManager;
import android.util.Base64;
import android.util.Log;
import androidx.annotation.MainThread;
import fm.akula.player.DiscoverDiagnostics.Event;
import fm.akula.player.DiscoverDiagnostics.Trace;
import org.json.JSONArray;
import java.io.BufferedInputStream;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.IntConsumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

final class DownloaderRuntime {
    private static final String PROGRESS = "AKULA_BYTES:";
    // yt-dlp treats bare words in --print as metadata field names, not literal text.
    private static final String METADATA = "[AKULA_METADATA]";
    private static final String FORMAT = "[AKULA_FORMAT]";
    private static final String TRANSFER = "[AKULA_TRANSFER]";
    private static final List<String> ARCHIVES = Arrays.asList("python.zip", "yt-dlp.zip");
    private static volatile Standby standby;
    private static boolean visible;

    @MainThread static void warmUp(Context app) {
        synchronized (Standby.class) { visible = true; }
        replenish(app);
    }

    @MainThread static void leaveDiscover() {
        synchronized (Standby.class) {
            visible = false;
            if (standby != null) standby.release.countDown();
            standby = null;
        }
    }

    static void replenish(Context app) {
        // Don't take the module installation lock on the UI thread.
        synchronized (Standby.class) {
            if (!visible || standby != null) return;
            Standby next = new Standby();
            standby = next;
            new Thread(() -> next.prepare(app), "Discover warmup").start();
        }
    }

    private static final class Standby implements AutoCloseable {
        final CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1);
        File data;
        Process child;
        boolean claimed;

        void prepare(Context app) {
            try {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                String path = modules(app);
                if (standby != this) return;
                data = Files.createTempDirectory(app.getCacheDir().toPath(), "discover-runtime-").toFile();
                // The child inherits this thread's nice value and will handle a foreground tap.
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DEFAULT);
                child = launch(app, data, path, List.of(), true);
                started.countDown();
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                // Initialize Android's certificate store in parallel with Python imports.
                // The transfer still reads fresh roots before it sends any arguments.
                for (TrustManager manager : trustManagers())
                    if (manager instanceof X509TrustManager trust) trust.getAcceptedIssuers();
                release.await(60, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (IOException | RuntimeException e) {
                Log.w("AkulaDownload", "Discover will prepare the downloader on demand", e);
            } finally {
                synchronized (Standby.class) {
                    if (standby == this) standby = null;
                }
                started.countDown();
                if (!claimed) close();
            }
        }

        static Standby take(Trace trace) throws InterruptedException {
            Standby next = standby;
            if (next == null) return null;
            if (next.started.getCount() != 0) {
                trace.mark(Event.WARMUP_WAIT);
                next.started.await();
                trace.mark(Event.WARMUP_READY);
            }
            boolean available = next.child != null && next.child.isAlive()
                    && new File(next.data, "stdout").isFile() && new File(next.data, "stderr").isFile();
            synchronized (Standby.class) {
                if (standby != next) return null;
                standby = null;
                next.claimed = available;
                next.release.countDown();
            }
            return next.claimed ? next : null;
        }

        @Override public void close() {
            if (child != null && child.isAlive()) child.destroyForcibly();
            if (data != null) AudioDownload.discard(data);
        }
    }

    private static boolean compiled(File code) {
        File cache = new File(code, "yt_dlp/extractor/youtube/__pycache__");
        String[] files = cache.list((dir, name) -> name.startsWith("_video.") && name.endsWith(".pyc"));
        return files != null && files.length > 0;
    }

    // zipimport compiles source on every launch. A normal module tree lets CPython
    // reuse bytecode; Android clears the private code cache on app and OS upgrades.
    private static synchronized String modules(Context app) throws IOException, InterruptedException {
        Path cache = app.getCodeCacheDir().toPath();
        Path ready = cache.resolve("downloader");
        if (Files.isRegularFile(ready.resolve("yt_dlp/__main__.py"))
                && Files.isRegularFile(ready.resolve("requests/__init__.py"))
                && Files.isRegularFile(ready.resolve("urllib3/__init__.py"))
                && Files.isRegularFile(ready.resolve("encodings/__init__.py"))) return ready.toString();

        // Publish both archives together, never a cancelled or half-installed tree.
        Path stage = cache.resolve("downloader.installing");
        if (Files.exists(ready)) AudioDownload.clean(ready);
        if (Files.exists(stage)) AudioDownload.clean(stage);
        Files.createDirectory(stage);
        try {
            app.getSystemService(StorageManager.class).setCacheBehaviorGroup(stage.toFile(), true);
            for (String name : ARCHIVES) {
                try (ZipInputStream zip = new ZipInputStream(
                        new BufferedInputStream(app.getAssets().open("runtime/" + name)))) {
                    for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) {
                        if (Thread.currentThread().isInterrupted()) throw new InterruptedException("Download cancelled.");
                        if (entry.isDirectory()) continue;
                        Path file = stage.resolve(entry.getName()).normalize();
                        if (!file.startsWith(stage)) throw new IOException("Invalid runtime asset path.");
                        if (!Files.isDirectory(file.getParent())) Files.createDirectories(file.getParent());
                        Files.copy(zip, file);
                        if (!file.toFile().setReadOnly()) throw new IOException("Could not protect the runtime asset.");
                    }
                }
            }
            return Files.move(stage, ready, StandardCopyOption.ATOMIC_MOVE).toString();
        } finally {
            if (Files.exists(stage)) AudioDownload.clean(stage);
        }
    }

    static String run(Context app, File workspace, List<String> options) throws IOException, InterruptedException {
        return run(app, workspace, options, null, null);
    }

    /** Reports downloaded bytes in thousandths of the known or estimated total, or -1 if unknown. */
    static String run(Context app, File workspace, List<String> options, IntConsumer progress, Trace trace)
            throws IOException, InterruptedException {
        try (Standby ready = progress == null ? null : Standby.take(trace)) {
            File data = ready == null ? Files.createDirectory(new File(workspace, "runtime").toPath()).toFile()
                    : ready.data;
            return execute(app, data, options, progress, trace, ready == null ? null : ready.child);
        } finally {
            if (progress != null) replenish(app);
        }
    }

    private static String execute(Context app, File data, List<String> options, IntConsumer progress,
                                  Trace trace, Process preload) throws IOException, InterruptedException {
        String pythonPath;
        try {
            pythonPath = modules(app);
            if (trace != null) {
                trace.mark(compiled(new File(pythonPath)) ? Event.MODULES_CACHED : Event.MODULES_COLD);
                trace.mark(Event.MODULES_READY);
            }
        } catch (IOException e) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException("Download cancelled.");
            if (preload != null) {
                preload.destroyForcibly();
                preload = null;
            }
            if (trace != null) trace.mark(Event.ARCHIVE_FALLBACK);
            Log.w("AkulaDownload", "Code cache unavailable; using private runtime archives", e);
            List<String> archives = new ArrayList<>();
            for (String name : ARCHIVES) {
                File archive = new File(data, name);
                try (InputStream src = app.getAssets().open("runtime/" + name)) {
                    Files.copy(src, archive.toPath());
                }
                archives.add(archive.getAbsolutePath());
            }
            pythonPath = String.join(File.pathSeparator, archives);
        }
        File certs = new File(data, "roots.pem");
        writeTrustRoots(certs);
        if (trace != null) trace.mark(Event.TRUST_READY);
        File bin = new File(app.getApplicationInfo().nativeLibraryDir);
        List<String> command = new ArrayList<>(Arrays.asList("--ignore-config", "--no-cache-dir", "--no-plugin-dirs",
                "--compat-options", "no-certifi",
                "--no-remote-components", "--no-js-runtimes", "--js-runtimes",
                "quickjs:" + new File(bin, "libquickjs.so").getAbsolutePath(),
                "--ffmpeg-location", new File(bin, "libffmpeg.so").getAbsolutePath()));
        command.addAll(options);
        if (progress != null) {
            int end = command.indexOf("--");
            // --print can imply simulation or quiet mode. Preserve the real transfer and its normal output.
            command.addAll(end < 0 ? command.size() : end, Arrays.asList(
                    "--print", "pre_process:" + METADATA, "--print", "before_dl:" + FORMAT,
                    "--print", "post_process:" + TRANSFER, "--no-simulate", "--no-quiet", "--progress", "--newline",
                    "--progress-template", "download:" + PROGRESS
                            + "%(progress.downloaded_bytes|-1)d:%(progress.total_bytes,progress.total_bytes_estimate|-1)d"));
        }
        File stdout = new File(data, "stdout"), stderr = new File(data, "stderr");
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException("Download cancelled.");
        Process child;
        if (preload == null || !preload.isAlive()) {
            child = launch(app, data, pythonPath, command, progress != null);
        } else {
            child = preload;
            try (var request = child.getOutputStream()) {
                request.write(new JSONArray(command).toString().getBytes(StandardCharsets.UTF_8));
            }
        }
        int exit;
        try {
            if (trace != null) trace.mark(child == preload ? Event.PROCESS_DISPATCHED : Event.PROCESS_STARTED);
            exit = progress == null ? child.waitFor() : waitForDownload(child, stdout, progress, trace);
            if (trace != null) trace.mark(Event.PROCESS_FINISHED);
        } finally {
            if (child.isAlive()) child.destroyForcibly();
        }
        if (exit != 0) {
            String detail = tail(stderr).trim().replaceAll("https?://\\S+", "[media URL]");
            if (detail.contains("Sign in to confirm") || detail.contains("Private video")
                    || detail.contains("only available to registered users")) {
                if (trace != null) trace.mark(Event.VERIFICATION_REQUIRED);
                throw new IOException("YouTube requires sign-in or verification for this video. Nothing was saved.");
            }
            if (detail.contains("Requested format is not available")) {
                if (trace != null) trace.mark(Event.NO_AUDIO_FORMAT);
                throw new IOException("No accessible audio format was offered for this link.");
            }
            throw new IOException("Downloader exited with code " + exit + (detail.isEmpty() ? "." : ": "
                    + detail.substring(detail.lastIndexOf('\n') + 1)));
        }
        return tail(stdout).trim();
    }

    private static Process launch(Context app, File data, String path, List<String> args, boolean transfer)
            throws IOException {
        File python = new File(app.getApplicationInfo().nativeLibraryDir, "libpython.so");
        List<String> command = new ArrayList<>(List.of(python.getAbsolutePath(), "-S", "-P"));
        if (transfer) {
            // No arguments means import now and wait for one JSON request on stdin.
            File launcher = new File(data, "discover.py");
            try (InputStream in = app.getAssets().open("discover.py")) {
                Files.copy(in, launcher.toPath());
            }
            command.add(launcher.getAbsolutePath());
        } else command.addAll(List.of("-m", "yt_dlp"));
        command.addAll(args);
        ProcessBuilder builder = new ProcessBuilder(command).directory(data)
                .redirectOutput(new File(data, "stdout")).redirectError(new File(data, "stderr"));
        Map<String,String> env = builder.environment();
        if (transfer) env.put("PYTHONUNBUFFERED", "1");
        env.put("PYTHONHOME", data.getAbsolutePath());
        env.put("PYTHONPATH", path);
        env.put("SSL_CERT_FILE", new File(data, "roots.pem").getAbsolutePath());
        env.put("HOME", data.getAbsolutePath());
        env.put("TMPDIR", data.getAbsolutePath());
        return builder.start();
    }

    private static int waitForDownload(Process child, File stdout, IntConsumer progress, Trace trace)
            throws IOException, InterruptedException {
        // Poll a regular file so a silent downloader never blocks cancellation on a pipe read.
        try (InputStream in = new BufferedInputStream(new FileInputStream(stdout))) {
            StringBuilder line = new StringBuilder();
            boolean done, receiving = false;
            do {
                done = child.waitFor(receiving ? 100 : 25, TimeUnit.MILLISECONDS);
                for (int b; (b = in.read()) != -1; ) {
                    if (b == '\n') {
                        if (line.indexOf(PROGRESS) == 0) {
                            progress.accept(parseProgress(line.substring(PROGRESS.length()), trace));
                            receiving = true;
                        } else if (line.indexOf("AKULA_STEP:") == 0) {
                            trace.step(line.toString());
                        } else if ("AKULA_JS_CPU:UNAVAILABLE".contentEquals(line)) {
                            trace.mark(Event.JAVASCRIPT_CPU_UNAVAILABLE);
                        } else if ("AKULA_POOL:READY".contentEquals(line)) {
                            trace.mark(Event.HTTP_POOL_READY);
                        } else if ("AKULA_POOL:UNAVAILABLE".contentEquals(line)) {
                            trace.mark(Event.HTTP_POOL_UNAVAILABLE);
                            Log.w("AkulaDownload", "Pooled HTTP transport unavailable");
                        } else if (METADATA.contentEquals(line)) trace.mark(Event.METADATA_READY);
                        else if (FORMAT.contentEquals(line)) trace.mark(Event.FORMAT_SELECTED);
                        else if (TRANSFER.contentEquals(line)) trace.mark(Event.TRANSFER_FINISHED);
                        else if (line.indexOf("[youtube] ") == 0) markExtraction(line, trace);
                        line.setLength(0);
                    } else if (b != '\r' && line.length() < 128) {
                        line.append((char) b);
                    }
                }
            } while (!done);
            return child.exitValue();
        }
    }

    // Only record known stage names; lines can contain a URL or a video ID.
    private static void markExtraction(StringBuilder line, Trace trace) {
        if (line.indexOf("[youtube] Extracting URL:") == 0) trace.mark(Event.EXTRACTOR_READY);
        else if (line.indexOf(": Downloading webpage") >= 0) trace.mark(Event.WATCH_PAGE_REQUEST);
        else if (line.indexOf(" player API JSON") >= 0) trace.mark(Event.PLAYER_API_REQUEST);
        else if (line.indexOf(": Downloading player ") >= 0) trace.mark(Event.PLAYER_SCRIPT_REQUEST);
        else if (line.indexOf("Solving JS challenges using ") >= 0) trace.mark(Event.JAVASCRIPT_STARTED);
        else if (line.indexOf(": Downloading m3u8") >= 0 || line.indexOf(": Downloading MPD") >= 0)
            trace.mark(Event.MANIFEST_REQUEST);
    }

    private static int parseProgress(String bytes, Trace trace) {
        int separator = bytes.indexOf(':');
        if (separator < 0) return -1;
        try {
            long downloaded = Long.parseLong(bytes.substring(0, separator));
            if (downloaded > 0) trace.mark(Event.FIRST_BYTES);
            long total = Long.parseLong(bytes.substring(separator + 1));
            return downloaded < 0 || total <= 0 ? -1 : (int) Math.min(1000, downloaded * 1000.0 / total);
        } catch (NumberFormatException ignored) { return -1; }
    }

    private static String tail(File file) throws IOException {
        try (RandomAccessFile in = new RandomAccessFile(file, "r")) {
            int size = (int) Math.min(in.length(), 4096);
            byte[] bytes = new byte[size];
            in.seek(in.length() - size);
            in.readFully(bytes);
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    private static TrustManager[] trustManagers() throws IOException {
        try {
            TrustManagerFactory factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            factory.init((KeyStore)null);
            return factory.getTrustManagers();
        } catch (GeneralSecurityException e) { throw new IOException("Could not initialize Android trust.", e); }
    }

    private static void writeTrustRoots(File file) throws IOException {
        // Native OpenSSL cannot read Android's trust manager directly. Never disable peer verification.
        try (BufferedWriter out = Files.newBufferedWriter(file.toPath(), StandardCharsets.US_ASCII)) {
            int count = 0;
            for (TrustManager manager : trustManagers()) {
                if (!(manager instanceof X509TrustManager trust)) continue;
                for (X509Certificate root : trust.getAcceptedIssuers()) {
                    out.write("-----BEGIN CERTIFICATE-----\n");
                    out.write(Base64.encodeToString(root.getEncoded(), Base64.DEFAULT).trim());
                    out.write("\n-----END CERTIFICATE-----\n");
                    count++;
                }
            }
            if (count == 0) throw new IOException("Android supplied no trusted certificates.");
        } catch (GeneralSecurityException e) { throw new IOException("Could not read Android's trusted certificates.", e); }
    }
}
