package fm.akula.player;

import android.content.Context;
import android.util.Base64;
import java.io.BufferedWriter;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

final class DownloaderRuntime {
    static String run(Context app, File workspace, List<String> options) throws IOException, InterruptedException {
        File data = Files.createDirectory(new File(workspace, "runtime").toPath()).toFile();
        for (String name : new String[]{"python.zip", "yt-dlp.zip"}) {
            try (InputStream src = app.getAssets().open("runtime/" + name)) {
                Files.copy(src, new File(data, name).toPath());
            }
        }
        File certs = new File(data, "roots.pem");
        writeTrustRoots(certs);
        File bin = new File(app.getApplicationInfo().nativeLibraryDir);
        List<String> command = new ArrayList<>(Arrays.asList(new File(bin, "libpython.so").getAbsolutePath(),
                "-B", "-S", "-P", "-m", "yt_dlp", "--ignore-config", "--no-cache-dir", "--no-plugin-dirs",
                "--no-remote-components", "--no-js-runtimes", "--js-runtimes",
                "quickjs:" + new File(bin, "libquickjs.so").getAbsolutePath(),
                "--ffmpeg-location", new File(bin, "libffmpeg.so").getAbsolutePath()));
        command.addAll(options);
        File stdout = new File(data, "stdout"), stderr = new File(data, "stderr");
        ProcessBuilder builder = new ProcessBuilder(command).directory(data).redirectOutput(stdout).redirectError(stderr);
        Map<String,String> env = builder.environment();
        env.put("PYTHONHOME", data.getAbsolutePath());
        env.put("PYTHONPATH", new File(data, "python.zip") + File.pathSeparator + new File(data, "yt-dlp.zip"));
        env.put("SSL_CERT_FILE", certs.getAbsolutePath());
        env.put("HOME", data.getAbsolutePath());
        env.put("TMPDIR", data.getAbsolutePath());
        Process child = builder.start();
        int exit;
        try { exit = child.waitFor(); }
        catch (InterruptedException e) {
            child.destroyForcibly();
            throw e;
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
