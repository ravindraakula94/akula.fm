package fm.akula.player;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.text.Html;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URL;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.HttpsURLConnection;

class YouTube {
    private final Context context;
    private static final Pattern DOWNLOAD_LINK = Pattern.compile(
            "(?im)^\\s*(?:free\\s+)?download(?:\\s+(?:the\\s+)?(?:audio|video|track|song|file|mp3|music))?"
                    + "(?:\\s+here)?\\s*[:\\-]\\s*(https://[^\\s<>\"\\]]+)");
    private static final Pattern MEDIA_FILE = Pattern.compile("(?i).+\\.(?:mp3|m4[abv]|aac|flac|oga|ogg|opus|wav|mp4|webm|mov|mkv|mpeg|mpg)");

    YouTube(Context context) { this.context = context.getApplicationContext(); }

    record Video(String id, String title, String channel, String thumbnail) {
        String url() { return "https://www.youtube.com/watch?v=" + id; }
    }
    static Video fromLink(String input) {
        Uri uri = Uri.parse(input.trim());
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null) return null;
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        List<String> path = uri.getPathSegments();
        String id = null;
        if ("youtu.be".equals(host) && path.size() == 1) id = path.get(0);
        if ("youtube.com".equals(host) || "www.youtube.com".equals(host) || "m.youtube.com".equals(host)
                || "music.youtube.com".equals(host)) {
            if (path.size() == 1 && "watch".equals(path.get(0))) id = uri.getQueryParameter("v");
            if (path.size() == 2 && ("shorts".equals(path.get(0)) || "live".equals(path.get(0)))) id = path.get(1);
        }
        return id != null && id.matches("[A-Za-z0-9_-]{11}") ? new Video(id, "YouTube video", "YouTube", "") : null;
    }
    List<Video> search(String key, String query) throws IOException, JSONException {
        Uri endpoint = Uri.parse("https://www.googleapis.com/youtube/v3/search").buildUpon()
                .appendQueryParameter("part", "snippet").appendQueryParameter("type", "video")
                .appendQueryParameter("videoCategoryId", "10").appendQueryParameter("maxResults", "20")
                .appendQueryParameter("fields", "items(id/videoId,snippet(title,channelTitle,thumbnails(medium/url,default/url)))")
                .appendQueryParameter("q", query).build();
        return parse(get(endpoint, key));
    }
    URI downloadFor(String key, Video video) throws IOException, JSONException {
        Uri endpoint = Uri.parse("https://www.googleapis.com/youtube/v3/videos").buildUpon()
                .appendQueryParameter("part", "snippet").appendQueryParameter("id", video.id())
                .appendQueryParameter("fields", "items(id,snippet/description)").build();
        JSONArray items = new JSONObject(get(endpoint, key)).getJSONArray("items");
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.getJSONObject(i);
            if (video.id().equals(item.getString("id")))
                return creatorFile(item.getJSONObject("snippet").getString("description"));
        }
        throw new IOException("This video is no longer available.");
    }
    static URI creatorFile(String description) {
        Matcher matches = DOWNLOAD_LINK.matcher(description);
        while (matches.find()) {
            String candidate = matches.group(1);
            try {
                URI file = AudioDownload.link(candidate);
                if (file.getPath() != null && MEDIA_FILE.matcher(file.getPath()).matches()) return file;
            }
            catch (IllegalArgumentException ignored) { /* Not an external downloadable source. */ }
        }
        return null;
    }
    String get(Uri endpoint, String key) throws IOException {
        HttpsURLConnection connection = (HttpsURLConnection) new URL(endpoint.toString()).openConnection();
        try {
            connection.setConnectTimeout(8000);
            connection.setReadTimeout(10000);
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setRequestProperty("X-Goog-Api-Key", key);
            connection.setRequestProperty("X-Android-Package", context.getPackageName());
            connection.setRequestProperty("X-Android-Cert", signingFingerprint(context));
            int code = connection.getResponseCode();
            if (code != 200) {
                InputStream error = connection.getErrorStream();
                String body = error == null ? "" : read(error);
                throw new IOException(errorMessage(code, body));
            }
            return read(connection.getInputStream());
        } finally { connection.disconnect(); }
    }
    static String signingFingerprint(Context context) throws IOException {
        try {
            PackageInfo pkg = context.getPackageManager().getPackageInfo(context.getPackageName(),
                    PackageManager.GET_SIGNING_CERTIFICATES);
            byte[] hash = MessageDigest.getInstance("SHA-1").digest(
                    pkg.signingInfo.getApkContentsSigners()[0].toByteArray());
            StringBuilder result = new StringBuilder();
            for (byte b : hash) result.append(String.format(Locale.ROOT, "%02X", b & 0xff));
            return result.toString();
        } catch (PackageManager.NameNotFoundException | NoSuchAlgorithmException e) {
            throw new IOException("Couldn't identify this Android installation.", e);
        }
    }
    static String errorMessage(int code, String body) {
        if (code == 429 || body.contains("quotaExceeded") || body.contains("dailyLimitExceeded"))
            return "YouTube's API quota is used up. Try again after the quota resets.";
        if (code == 400 || code == 401 || code == 403)
            return "YouTube rejected the search (HTTP " + code + "). Check the API key, API enablement and restrictions.";
        return "YouTube request failed (HTTP " + code + "). Try again later.";
    }
    private static String read(InputStream stream) throws IOException {
        StringBuilder s = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) s.append(line);
        }
        return s.toString();
    }
    static List<Video> parse(String json) throws JSONException {
        List<Video> videos = new ArrayList<>();
        JSONArray items = new JSONObject(json).getJSONArray("items");
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.getJSONObject(i);
            String id = item.getJSONObject("id").getString("videoId");
            if (!id.matches("[A-Za-z0-9_-]{11}")) continue;
            JSONObject snippet = item.getJSONObject("snippet");
            String thumbnail = "";
            JSONObject sizes = snippet.optJSONObject("thumbnails");
            if (sizes != null) {
                for (String size : new String[]{"medium", "default"}) {
                    JSONObject image = sizes.optJSONObject(size);
                    if (image == null) continue;
                    String url = image.optString("url", "");
                    Uri uri = Uri.parse(url);
                    String host = uri.getHost();
                    if ("https".equalsIgnoreCase(uri.getScheme()) && uri.getUserInfo() == null && host != null
                            && (host.endsWith(".ytimg.com") || host.equals("img.youtube.com"))) {
                        thumbnail = url;
                        break;
                    }
                }
            }
            videos.add(new Video(id, plain(snippet.getString("title")), plain(snippet.getString("channelTitle")), thumbnail));
        }
        return videos;
    }
    private static String plain(String text) {
        return Html.fromHtml(text, Html.FROM_HTML_MODE_COMPACT).toString();
    }
}
