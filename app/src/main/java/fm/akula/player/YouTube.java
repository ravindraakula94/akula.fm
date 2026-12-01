package fm.akula.player;

import android.net.Uri;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import javax.net.ssl.HttpsURLConnection;

class YouTube {
    private static final int MAX_RESULTS = 20;
    private static final int MAX_INNERTUBE_BYTES = 4 * 1024 * 1024;
    private static final int MAX_HTML_BYTES = 6 * 1024 * 1024;
    private static final String VIDEO_ID = "[A-Za-z0-9_-]{11}";
    private static final String CLIENT_VERSION = "2.20260401.00.00";
    private static final String VIDEO_FILTER = "EgIQAQ==";
    private static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/135.0.0.0 Safari/537.36";
    private static final Set<String> SKIP_CONTAINERS = Set.of(
            "adSlotRenderer", "promotedSparklesWebRenderer", "promotedVideoRenderer", "searchPyvRenderer");
    private static final Set<String> VIDEO_RENDERERS = Set.of(
            "videoRenderer", "compactVideoRenderer", "gridVideoRenderer", "playlistVideoRenderer");

    private static final String LENGTH = "\\d{1,2}(:\\d{2}){1,2}";

    record Video(String id, String title, String channel, String thumbnail, String length, String views) {
        Video(String id, String title, String channel, String thumbnail) { this(id, title, channel, thumbnail, "", ""); }
        String url() { return "https://www.youtube.com/watch?v=" + id; }
    }

    private record Parsed(List<Video> videos, boolean confirmedEmpty) {}

    List<Video> search(String query) throws IOException, JSONException {
        Exception primaryFailure = null;
        try {
            Parsed primary = parseSearch(postInnerTube(query));
            if (!primary.videos().isEmpty() || primary.confirmedEmpty()) return primary.videos();
        } catch (IOException | JSONException e) {
            primaryFailure = e;
        }
        if (Thread.currentThread().isInterrupted()) throw new IOException("Search cancelled.");
        try {
            String initialData = extractInitialData(fetchResultsPage(query));
            if (initialData == null) throw new JSONException("YouTube search data was not found in the page.");
            Parsed fallback = parseSearch(initialData);
            if (!fallback.videos().isEmpty() || fallback.confirmedEmpty() || primaryFailure == null) return fallback.videos();
        } catch (IOException | JSONException e) {
            if (primaryFailure instanceof IOException io) throw io;
            if (e instanceof IOException io) throw io;
            if (primaryFailure instanceof JSONException json) throw json;
            throw (JSONException) e;
        }
        if (primaryFailure instanceof IOException io) throw io;
        throw (JSONException) primaryFailure;
    }

    String postInnerTube(String query) throws IOException {
        byte[] payload;
        try {
            JSONObject client = new JSONObject()
                    .put("clientName", "WEB")
                    .put("clientVersion", CLIENT_VERSION)
                    .put("hl", "en");
            JSONObject body = new JSONObject()
                    .put("context", new JSONObject().put("client", client))
                    .put("query", query)
                    .put("params", VIDEO_FILTER);
            payload = body.toString().getBytes(StandardCharsets.UTF_8);
        } catch (JSONException e) {
            throw new IOException("Could not build YouTube search request.", e);
        }
        HttpsURLConnection connection = (HttpsURLConnection)
                new URL("https://www.youtube.com/youtubei/v1/search?prettyPrint=false").openConnection();
        try {
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(8000);
            connection.setReadTimeout(10000);
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("Accept-Language", "en-US,en;q=0.9");
            connection.setRequestProperty("Origin", "https://www.youtube.com");
            connection.setRequestProperty("Referer", "https://www.youtube.com/");
            connection.setRequestProperty("X-YouTube-Client-Name", "1");
            connection.setRequestProperty("X-YouTube-Client-Version", CLIENT_VERSION);
            connection.setRequestProperty("User-Agent", USER_AGENT);
            try (OutputStream out = connection.getOutputStream()) {
                out.write(payload);
            }
            int code = connection.getResponseCode();
            if (code != 200) {
                InputStream error = connection.getErrorStream();
                String detail = error == null ? "" : read(error, 65536);
                throw new IOException(errorMessage(code, detail));
            }
            return read(connection.getInputStream(), MAX_INNERTUBE_BYTES);
        } finally { connection.disconnect(); }
    }

    String fetchResultsPage(String query) throws IOException {
        Uri endpoint = Uri.parse("https://www.youtube.com/results").buildUpon()
                .appendQueryParameter("search_query", query)
                .appendQueryParameter("sp", VIDEO_FILTER)
                .build();
        HttpsURLConnection connection = (HttpsURLConnection) new URL(endpoint.toString()).openConnection();
        try {
            connection.setRequestMethod("GET");
            connection.setConnectTimeout(8000);
            connection.setReadTimeout(12000);
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setRequestProperty("Accept", "text/html,application/xhtml+xml");
            connection.setRequestProperty("Accept-Language", "en-US,en;q=0.9");
            connection.setRequestProperty("User-Agent", USER_AGENT);
            int code = connection.getResponseCode();
            if (code != 200) throw new IOException(errorMessage(code, ""));
            return read(connection.getInputStream(), MAX_HTML_BYTES);
        } finally { connection.disconnect(); }
    }

    static String errorMessage(int code, String body) {
        if (code == 429) return "YouTube is temporarily rate-limiting searches. Try again in a moment.";
        if (code == 400 || code == 403) return "YouTube rejected the search (HTTP " + code + "). Try again later.";
        return "YouTube search failed (HTTP " + code + "). Try again later.";
    }

    private static String read(InputStream stream, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int n;
        try (InputStream in = stream) {
            while ((n = in.read(buffer)) != -1) {
                if (Thread.currentThread().isInterrupted()) throw new IOException("Search cancelled.");
                if (out.size() + n > maxBytes) throw new IOException("YouTube returned an unexpectedly large response.");
                out.write(buffer, 0, n);
            }
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    static String extractInitialData(String html) {
        if (html == null || html.isEmpty()) return null;
        int from = 0;
        while (from < html.length()) {
            int idx = html.indexOf("ytInitialData", from);
            if (idx < 0) return null;
            from = idx + "ytInitialData".length();
            if (idx > 0 && isIdentifierChar(html.charAt(idx - 1))) continue;
            int pos = from;
            if (pos < html.length() && (html.charAt(pos) == '"' || html.charAt(pos) == '\'')) {
                pos++;
                if (pos >= html.length() || html.charAt(pos) != ']') continue;
                pos++;
            } else if (pos < html.length() && isIdentifierChar(html.charAt(pos))) {
                continue;
            }
            pos = skipSpaces(html, pos);
            if (pos >= html.length() || html.charAt(pos) != '=') continue;
            pos = skipSpaces(html, pos + 1);
            if (pos >= html.length()) return null;
            if (html.charAt(pos) == '{') {
                String json = sliceJsonObject(html, pos);
                if (json != null) return json;
            } else if (html.startsWith("JSON.parse(", pos)) {
                pos = skipSpaces(html, pos + "JSON.parse(".length());
                if (pos < html.length() && (html.charAt(pos) == '\'' || html.charAt(pos) == '"')) {
                    String decoded = decodeJsString(html, pos);
                    if (decoded != null && decoded.startsWith("{")) return decoded;
                }
            }
        }
        return null;
    }

    private static boolean isIdentifierChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }

    private static int skipSpaces(String text, int pos) {
        while (pos < text.length() && Character.isWhitespace(text.charAt(pos))) pos++;
        return pos;
    }

    private static String sliceJsonObject(String text, int start) {
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inString) {
                if (escaped) escaped = false;
                else if (c == '\\') escaped = true;
                else if (c == '"') inString = false;
                continue;
            }
            if (c == '"') inString = true;
            else if (c == '{') depth++;
            else if (c == '}') {
                depth--;
                if (depth == 0) return text.substring(start, i + 1);
            }
        }
        return null;
    }

    private static String decodeJsString(String text, int quotePos) {
        char quote = text.charAt(quotePos);
        StringBuilder out = new StringBuilder();
        for (int i = quotePos + 1; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == quote) return out.toString();
            if (c != '\\') { out.append(c); continue; }
            if (++i >= text.length()) return null;
            char esc = text.charAt(i);
            switch (esc) {
                case '\\', '\'', '"', '/' -> out.append(esc);
                case 'n' -> out.append('\n');
                case 'r' -> out.append('\r');
                case 't' -> out.append('\t');
                case 'b' -> out.append('\b');
                case 'f' -> out.append('\f');
                case 'x' -> {
                    if (i + 2 >= text.length()) return null;
                    int hex = parseHex(text, i + 1, 2);
                    if (hex < 0) return null;
                    out.append((char) hex);
                    i += 2;
                }
                case 'u' -> {
                    if (i + 4 >= text.length()) return null;
                    int hex = parseHex(text, i + 1, 4);
                    if (hex < 0) return null;
                    out.append((char) hex);
                    i += 4;
                }
                default -> out.append(esc);
            }
        }
        return null;
    }

    private static int parseHex(String text, int start, int len) {
        int value = 0;
        for (int i = 0; i < len; i++) {
            int digit = Character.digit(text.charAt(start + i), 16);
            if (digit < 0) return -1;
            value = (value << 4) | digit;
        }
        return value;
    }

    static List<Video> parse(String json) throws JSONException {
        return parseSearch(json).videos();
    }

    private static Parsed parseSearch(String json) throws JSONException {
        JSONObject root = new JSONObject(json);
        Object scope = root.has("contents") ? root.opt("contents") : root;
        List<Video> videos = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        boolean[] noResults = { "0".equals(root.optString("estimatedResults", "")) };
        collect(scope, videos, seen, noResults);
        return new Parsed(Collections.unmodifiableList(videos), noResults[0]);
    }

    private static void collect(Object node, List<Video> videos, Set<String> seen, boolean[] noResults) {
        if (node == null || videos.size() >= MAX_RESULTS) return;
        if (node instanceof JSONArray array) {
            for (int i = 0; i < array.length() && videos.size() < MAX_RESULTS; i++) {
                collect(array.opt(i), videos, seen, noResults);
            }
            return;
        }
        if (!(node instanceof JSONObject obj)) return;
        Iterator<String> keys = obj.keys();
        while (keys.hasNext() && videos.size() < MAX_RESULTS) {
            String key = keys.next();
            if (SKIP_CONTAINERS.contains(key)) continue;
            Object value = obj.opt(key);
            if ("backgroundPromoRenderer".equals(key) || "messageRenderer".equals(key)) {
                noResults[0] = true;
            }
            if (VIDEO_RENDERERS.contains(key) && value instanceof JSONObject renderer) {
                Video video = fromVideoRenderer(renderer, seen);
                if (video != null) videos.add(video);
                continue;
            }
            if ("lockupViewModel".equals(key) && value instanceof JSONObject lockup) {
                Video video = fromLockup(lockup, seen);
                if (video != null) videos.add(video);
                continue;
            }
            collect(value, videos, seen, noResults);
        }
    }

    private static Video fromVideoRenderer(JSONObject renderer, Set<String> seen) {
        String id = renderer.optString("videoId", "");
        if (!id.matches(VIDEO_ID) || seen.contains(id)) return null;
        String title = textOf(renderer.opt("title"));
        if (title.isEmpty()) return null;
        String channel = firstText(renderer, "ownerText", "longBylineText", "shortBylineText");
        if (channel.isEmpty()) channel = "YouTube";
        JSONObject thumb = renderer.optJSONObject("thumbnail");
        String thumbnail = bestThumbnail(thumb == null ? null : thumb.optJSONArray("thumbnails"), id);
        String length = textOf(renderer.opt("lengthText"));
        String views = firstText(renderer, "shortViewCountText", "viewCountText");
        seen.add(id);
        return new Video(id, title, channel, thumbnail, length.matches(LENGTH) ? length : "", views);
    }

    private static Video fromLockup(JSONObject lockup, Set<String> seen) {
        String type = lockup.optString("contentType", "");
        if (!type.isEmpty() && !"LOCKUP_CONTENT_TYPE_VIDEO".equals(type)) return null;
        String id = lockup.optString("contentId", "");
        if (!id.matches(VIDEO_ID) || seen.contains(id)) return null;
        JSONObject metadata = lockup.optJSONObject("metadata");
        JSONObject lockupMeta = metadata == null ? null : metadata.optJSONObject("lockupMetadataViewModel");
        if (lockupMeta == null) return null;
        String title = textOf(lockupMeta.opt("title"));
        if (title.isEmpty()) return null;
        String channel = lockupChannel(lockupMeta);
        if (channel.isEmpty()) channel = "YouTube";
        JSONArray sources = null;
        JSONObject contentImage = lockup.optJSONObject("contentImage");
        JSONObject thumbVm = contentImage == null ? null : contentImage.optJSONObject("thumbnailViewModel");
        if (thumbVm != null) {
            JSONObject image = thumbVm.optJSONObject("image");
            sources = image == null ? null : image.optJSONArray("sources");
        }
        String thumbnail = bestThumbnail(sources, id);
        seen.add(id);
        return new Video(id, title, channel, thumbnail, badgeLength(thumbVm), lockupViews(lockupMeta));
    }

    private static String badgeLength(Object node) {
        if (node instanceof JSONObject obj) {
            JSONObject badge = obj.optJSONObject("thumbnailBadgeViewModel");
            String text = badge == null ? "" : badge.optString("text", "").trim();
            if (text.matches(LENGTH)) return text;
            for (Iterator<String> keys = obj.keys(); keys.hasNext(); ) {
                String found = badgeLength(obj.opt(keys.next()));
                if (!found.isEmpty()) return found;
            }
        } else if (node instanceof JSONArray items) {
            for (int i = 0; i < items.length(); i++) {
                String found = badgeLength(items.opt(i));
                if (!found.isEmpty()) return found;
            }
        }
        return "";
    }

    private static String lockupViews(JSONObject lockupMeta) {
        JSONObject meta = lockupMeta.optJSONObject("metadata");
        JSONObject contentMeta = meta == null ? null : meta.optJSONObject("contentMetadataViewModel");
        JSONArray rows = contentMeta == null ? null : contentMeta.optJSONArray("metadataRows");
        for (int i = 1; rows != null && i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            JSONArray parts = row == null ? null : row.optJSONArray("metadataParts");
            for (int j = 0; parts != null && j < parts.length(); j++) {
                JSONObject part = parts.optJSONObject(j);
                String text = part == null ? "" : textOf(part.opt("text"));
                if (text.matches("(?i).*\\b(views?|watching)\\b.*")) return text;
            }
        }
        return "";
    }

    private static String lockupChannel(JSONObject lockupMeta) {
        JSONObject meta = lockupMeta.optJSONObject("metadata");
        JSONObject contentMeta = meta == null ? null : meta.optJSONObject("contentMetadataViewModel");
        JSONArray rows = contentMeta == null ? null : contentMeta.optJSONArray("metadataRows");
        if (rows == null || rows.length() == 0) return "";
        JSONObject firstRow = rows.optJSONObject(0);
        JSONArray parts = firstRow == null ? null : firstRow.optJSONArray("metadataParts");
        if (parts == null || parts.length() == 0) return "";
        JSONObject firstPart = parts.optJSONObject(0);
        return firstPart == null ? "" : textOf(firstPart.opt("text"));
    }

    private static String firstText(JSONObject parent, String... fields) {
        for (String field : fields) {
            String value = textOf(parent.opt(field));
            if (!value.isEmpty()) return value;
        }
        return "";
    }

    private static String textOf(Object node) {
        if (node instanceof String text) return text.trim();
        if (!(node instanceof JSONObject obj)) return "";
        String simple = obj.optString("simpleText", "").trim();
        if (!simple.isEmpty()) return simple;
        String content = obj.optString("content", "").trim();
        if (!content.isEmpty()) return content;
        JSONArray runs = obj.optJSONArray("runs");
        if (runs == null) return "";
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < runs.length(); i++) {
            JSONObject run = runs.optJSONObject(i);
            if (run != null) s.append(run.optString("text", ""));
        }
        return s.toString().trim();
    }

    private static String bestThumbnail(JSONArray items, String videoId) {
        String bestMedium = "";
        int bestMediumWidth = Integer.MAX_VALUE;
        String widest = "";
        int widestWidth = -1;
        if (items != null) {
            for (int i = 0; i < items.length(); i++) {
                JSONObject image = items.optJSONObject(i);
                if (image == null) continue;
                String url = safeThumbnailUrl(image.optString("url", ""));
                if (url.isEmpty()) continue;
                int width = image.optInt("width", 0);
                if (width >= 320 && width < bestMediumWidth) {
                    bestMedium = url;
                    bestMediumWidth = width;
                }
                if (width > widestWidth) {
                    widest = url;
                    widestWidth = width;
                }
            }
        }
        if (!bestMedium.isEmpty()) return bestMedium;
        if (!widest.isEmpty()) return widest;
        return "https://i.ytimg.com/vi/" + videoId + "/mqdefault.jpg";
    }

    private static String safeThumbnailUrl(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String url = raw.startsWith("//") ? "https:" + raw : raw;
        Uri uri = Uri.parse(url);
        String host = uri.getHost();
        if ("https".equalsIgnoreCase(uri.getScheme()) && uri.getUserInfo() == null && host != null
                && (host.endsWith(".ytimg.com") || host.equals("img.youtube.com"))) {
            return url;
        }
        return "";
    }
}
