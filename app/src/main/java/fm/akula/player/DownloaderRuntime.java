package fm.akula.player;

import android.content.Context;
import android.os.storage.StorageManager;
import android.util.Base64;
import android.util.Log;
import androidx.annotation.MainThread;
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
    private static final List<String> ARCHIVES = Arrays.asList("python.zip", "yt-dlp.zip");
    private static volatile CountDownLatch warmup;
    private static volatile boolean transferWaiting;

    // Only Discover's visibility hook schedules this. Keep it independent of the
    // Activity and never acquire the module installation lock on the main thread.
    @MainThread static void warmUp(Context app) {
        if (warmup != null) return;
        CountDownLatch done = new CountDownLatch(1);
        warmup = done;
        new Thread(() -> {
            try {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                File code = new File(modules(app));
                if (!transferWaiting && !compiled(code)) importExtractors(app, code);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (IOException | RuntimeException e) {
                Log.w("AkulaDownload", "Discover will prepare the downloader on demand", e);
            } finally {
                done.countDown();
            }
        }, "Discover warmup").start();
    }

    private static boolean compiled(File code) {
        File cache = new File(code, "yt_dlp/extractor/youtube/__pycache__");
        String[] files = cache.list((dir, name) -> name.startsWith("_video.") && name.endsWith(".pyc"));
        return files != null && files.length > 0;
    }

    private static void importExtractors(Context app, File code) throws IOException, InterruptedException {
        File python = new File(app.getApplicationInfo().nativeLibraryDir, "libpython.so");
        // Imports only: no downloader invocation, plugin discovery, URL or user input.
        ProcessBuilder builder = new ProcessBuilder(python.getAbsolutePath(), "-S", "-P", "-c",
                "import yt_dlp.extractor.extractors, yt_dlp.extractor.youtube, yt_dlp.extractor.generic")
                .directory(code);
        Map<String, String> env = builder.environment();
        for (String key : new String[]{"PYTHONPATH", "PYTHONHOME", "HOME", "TMPDIR"})
            env.put(key, code.getAbsolutePath());
        Process child = builder.start();
        try {
            if (!child.waitFor(20, TimeUnit.SECONDS) || child.exitValue() != 0)
                throw new IOException("Could not warm up the packaged extractors.");
        } finally {
            if (child.isAlive()) child.destroyForcibly();
        }
    }

    // zipimport compiles source on every launch. A normal module tree lets CPython
    // reuse bytecode; Android clears the private code cache on app and OS upgrades.
    private static synchronized String modules(Context app) throws IOException, InterruptedException {
        Path cache = app.getCodeCacheDir().toPath();
        Path ready = cache.resolve("downloader");
        if (Files.isRegularFile(ready.resolve("yt_dlp/__main__.py"))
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
        return run(app, workspace, options, null);
    }

    /** Reports downloaded bytes in thousandths of the known or estimated total, or -1 if unknown. */
    static String run(Context app, File workspace, List<String> options, IntConsumer progress)
            throws IOException, InterruptedException {
        // If still unpacking, let this transfer perform the imports. If they're
        // underway, share the work without making cancellation wait for Python.
        CountDownLatch done = warmup;
        if (done != null && done.getCount() != 0) {
            transferWaiting = true;
            done.await();
        }
        File data = Files.createDirectory(new File(workspace, "runtime").toPath()).toFile();
        String pythonPath;
        try {
            pythonPath = modules(app);
        } catch (IOException e) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException("Download cancelled.");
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
        File bin = new File(app.getApplicationInfo().nativeLibraryDir);
        List<String> command = new ArrayList<>(Arrays.asList(new File(bin, "libpython.so").getAbsolutePath(),
                "-S", "-P", "-m", "yt_dlp", "--ignore-config", "--no-cache-dir", "--no-plugin-dirs",
                "--no-remote-components", "--no-js-runtimes", "--js-runtimes",
                "quickjs:" + new File(bin, "libquickjs.so").getAbsolutePath(),
                "--ffmpeg-location", new File(bin, "libffmpeg.so").getAbsolutePath()));
        command.addAll(options);
        if (progress != null) {
            int end = command.indexOf("--");
            command.addAll(end < 0 ? command.size() : end, Arrays.asList("--progress", "--newline",
                    "--progress-template", "download:" + PROGRESS
                            + "%(progress.downloaded_bytes|-1)d:%(progress.total_bytes,progress.total_bytes_estimate|-1)d"));
        }
        File stdout = new File(data, "stdout"), stderr = new File(data, "stderr");
        ProcessBuilder builder = new ProcessBuilder(command).directory(data).redirectOutput(stdout).redirectError(stderr);
        Map<String,String> env = builder.environment();
        if (progress != null) env.put("PYTHONUNBUFFERED", "1");
        env.put("PYTHONHOME", data.getAbsolutePath());
        env.put("PYTHONPATH", pythonPath);
        env.put("SSL_CERT_FILE", certs.getAbsolutePath());
        env.put("HOME", data.getAbsolutePath());
        env.put("TMPDIR", data.getAbsolutePath());
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException("Download cancelled.");
        Process child = builder.start();
        int exit;
        try {
            exit = progress == null ? child.waitFor() : waitForDownload(child, stdout, progress);
        } finally {
            if (child.isAlive()) child.destroyForcibly();
        }
        if (exit != 0) {
            String detail = tail(stderr).trim().replaceAll("https?://\\S+", "[media URL]");
            if (detail.contains("Sign in to confirm") || detail.contains("Private video")
                    || detail.contains("only available to registered users"))
                throw new IOException("YouTube requires sign-in or verification for this video. Nothing was saved.");
            if (detail.contains("Requested format is not available"))
                throw new IOException("No accessible audio format was offered for this link.");
            throw new IOException("Downloader exited with code " + exit + (detail.isEmpty() ? "." : ": "
                    + detail.substring(detail.lastIndexOf('\n') + 1)));
        }
        return tail(stdout).trim();
    }

    private static int waitForDownload(Process child, File stdout, IntConsumer progress)
            throws IOException, InterruptedException {
        // Poll a regular file so a silent downloader never blocks cancellation on a pipe read.
        try (InputStream in = new BufferedInputStream(new FileInputStream(stdout))) {
            StringBuilder line = new StringBuilder();
            boolean done;
            do {
                done = child.waitFor(100, TimeUnit.MILLISECONDS);
                for (int b; (b = in.read()) != -1; ) {
                    if (b == '\n') {
                        if (line.indexOf(PROGRESS) == 0) progress.accept(parseProgress(line.substring(PROGRESS.length())));
                        line.setLength(0);
                    } else if (b != '\r' && line.length() < 128) {
                        line.append((char) b);
                    }
                }
            } while (!done);
            return child.exitValue();
        }
    }

    private static int parseProgress(String bytes) {
        int separator = bytes.indexOf(':');
        if (separator < 0) return -1;
        try {
            long downloaded = Long.parseLong(bytes.substring(0, separator));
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

    private static void writeTrustRoots(File file) throws IOException {
        // Native OpenSSL cannot read Android's trust manager directly. Never disable peer verification.
        try (BufferedWriter out = Files.newBufferedWriter(file.toPath(), StandardCharsets.US_ASCII)) {
            TrustManagerFactory factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            factory.init((KeyStore)null);
            int count = 0;
            for (TrustManager manager : factory.getTrustManagers()) {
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
