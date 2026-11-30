package fm.akula.player;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

final class CatalogHttp {
    private CatalogHttp() {}

    static JSONObject get(String address, int maxBytes) throws IOException, InterruptedException {
        return fetch(address, maxBytes, JSONObject.class, false);
    }

    static JSONObject getOptional(String address, int maxBytes) throws IOException, InterruptedException {
        return fetch(address, maxBytes, JSONObject.class, true);
    }

    static JSONArray getArray(String address, int maxBytes) throws IOException, InterruptedException {
        return fetch(address, maxBytes, JSONArray.class, false);
    }

    private static <T> T fetch(String address, int maxBytes, Class<T> type, boolean optional) throws IOException, InterruptedException {
        URL url = new URL(address);
        String host = url.getHost();
        String path = url.getPath();
        boolean allowed = switch (host) {
            case "musicbrainz.org" -> path.startsWith("/ws/2/");
            case "en.wikisource.org" -> path.equals("/w/api.php");
            case "itunes.apple.com" -> path.equals("/search") || path.equals("/lookup");
            case "lrclib.net" -> path.equals("/api/get-cached") || path.equals("/api/search");
            default -> false;
        };
        if (!"https".equals(url.getProtocol()) || url.getUserInfo() != null || url.getRef() != null
                || (url.getPort() != -1 && url.getPort() != 443) || !allowed) {
            throw new IOException("Unrecognized music information provider.");
        }
        if (maxBytes <= 0 || maxBytes > 8 * 1024 * 1024) throw new IllegalArgumentException("Invalid catalogue response limit");
        String data;
        try {
            data = read(url, maxBytes, optional);
        } catch (Busy busy) {
            if (busy.seconds > 5) throw busy;
            Thread.sleep(Math.max(1, busy.seconds) * 1000L);
            data = read(url, maxBytes, optional);
        }
        if (data == null) return null;
        try {
            JSONTokener tokener = new JSONTokener(data);
            Object value = tokener.nextValue();
            if (!type.isInstance(value) || tokener.nextClean() != 0) throw new IOException(host + " returned an unexpected response.");
            return type.cast(value);
        } catch (JSONException e) {
            throw new IOException(host + " returned unreadable catalogue data.", e);
        }
    }

    private static String read(URL url, int maxBytes, boolean optional) throws IOException, InterruptedException {
        interrupted();
        String host = url.getHost();
        HttpsURLConnection http = (HttpsURLConnection) url.openConnection();
        try {
            http.setRequestMethod("GET");
            http.setInstanceFollowRedirects(false);
            http.setUseCaches(false);
            http.setConnectTimeout(8000);
            http.setReadTimeout(12000);
            http.setRequestProperty("Accept", "application/json");
            http.setRequestProperty("User-Agent", "akula.fm/0.5.0 (https://github.com/ravindraakula94/akula.fm)");
            int status = http.getResponseCode();
            if (optional && status == 404) return null;
            if (status != 200) {
                String retry = http.getHeaderField("Retry-After");
                if ((status == 429 || status == 503) && retry != null && retry.matches("[0-9]{1,6}")) {
                    throw new Busy(host, status, Integer.parseInt(retry));
                }
                throw new IOException(host + " returned HTTP " + status + ".");
            }
            if (http.getContentLengthLong() > maxBytes) throw new IOException(host + " returned too much data.");
            try (InputStream input = http.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int n;
                while ((n = input.read(buffer)) != -1) {
                    interrupted();
                    if (out.size() + n > maxBytes) throw new IOException(host + " returned too much data.");
                    out.write(buffer, 0, n);
                }
                return new String(out.toByteArray(), StandardCharsets.UTF_8);
            }
        } finally { http.disconnect(); }
    }

    private static void interrupted() throws InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException("Lookup cancelled");
    }
    private static final class Busy extends IOException {
        final int seconds;
        Busy(String host, int code, int seconds) {
            super(host + " returned HTTP " + code + ". Try again in " + seconds + (seconds == 1 ? " second." : " seconds."));
            this.seconds = seconds;
        }
    }
}
