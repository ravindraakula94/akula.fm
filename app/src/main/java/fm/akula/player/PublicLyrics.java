package fm.akula.player;

import java.io.IOException;
import java.io.StringReader;
import java.net.URLEncoder;
import java.text.Normalizer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.json.JSONArray;
import org.json.JSONObject;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

/** On-demand reads from English Wikisource. A search result is not a license grant. */
final class PublicLyrics {
    record Edition(String title, long pageId) {}
    record Text(String body, String sourceUrl, String credit) {}

    interface Api { JSONObject get(String query) throws IOException, InterruptedException; }

    private record Hit(Edition edition, int rank, boolean hub, boolean poem) {}

    private static final String BASE = "https://en.wikisource.org/w/";
    private static final int MAX_BYTES = 384 * 1024, MAX_RESULTS = 12;
    private static long lastRequestNs;
    private static final String SEARCH_PROPS = "&prop=pageprops%7Ctemplates&ppprop=disambiguation"
            + "&tltemplates=Template:Versions%7CTemplate:Disambiguation%7CTemplate:Disambig"
            + "%7CTemplate:Ppoem%7CTemplate:Poem&tllimit=100";
    private static final String PARSE = "action=parse&disableeditsection=1&disablelimitreport=1&prop=";
    private static final String PROOF = "wikitext%7Ccategories%7Ctemplates%7Crevid";
    private static final Pattern PD_OLD = Pattern.compile("(?im)^[\\t ]*\\{\\{[\\t ]*PD-old[\\t ]*}}[\\t ]*$");
    private static final Pattern WIKI_TOKENS = Pattern.compile("\\{\\{|}}|\\[\\[|]]|<(/?)([A-Za-z][A-Za-z0-9:-]*)\\b[^<>]*>");
    private static final Pattern PAGES = Pattern.compile("(?i)<pages\\s+([^<>]{1,2048})/\\s*>");
    private static final Pattern INDEX = Pattern.compile("(?i)(?:^|\\s)index\\s*=\\s*(?:\"([^\"]+)\"|'([^']+)'|([^\\s\"'<>]+))");
    private static final Pattern LITERAL_POEM = Pattern.compile("(?i)<poem\\s*>([^<>{}\\[\\]]{1,32000})</poem\\s*>");
    private static final Pattern BLOCK_COMMENT = Pattern.compile("(?s)<!--.*?(?:-->|\\z)");
    private static final Pattern RIGHTS_CONCERN = Pattern.compile(
            "(?:copyright|copyvio|fair use|non[- ]free|no (?:us )?licen[cs]e|licen[cs]e (?:review|dispute)|"
                    + "deletion|proposed delet|permission pending|wikisource translation|not proofread|problematic)");

    private PublicLyrics() {}

    static List<Edition> search(String title) throws IOException, InterruptedException { return search(title, PublicLyrics::get); }
    static Text read(Edition e) throws IOException, InterruptedException { return read(e, PublicLyrics::get); }

    static List<Edition> search(String title, Api api) throws IOException, InterruptedException {
        if (title == null || title.length() > 140 || title.matches("(?s).*\\p{Cntrl}.*"))
            throw new IllegalArgumentException("Enter a single-line song title of 140 characters or fewer.");
        String query = key(title);
        if (query.isEmpty()) throw new IllegalArgumentException("Enter a song title containing a letter or number.");
        List<Hit> hits = hits(call(api, "action=query&generator=search&gsrnamespace=0&gsrlimit=16&gsrsearch="
                + encode("intitle:\"" + query + "\"") + SEARCH_PROPS));
        hits.sort(Comparator.comparing((Hit h) -> !h.poem()).thenComparingInt(Hit::rank));
        LinkedHashMap<Long, Edition> editions = new LinkedHashMap<>();
        Edition hub = null;
        for (Hit h : hits) {
            if (h.hub()) {
                if (key(h.edition().title()).equals(query)) hub = h.edition();
            } else if (matches(h.edition().title(), query)) add(editions, h.edition());
        }
        // Some versions pages use historical spellings unrelated to the modern search title.
        // Follow only one exact-title index, one hop, never ordinary article/navigation links.
        if (editions.isEmpty() && hub != null) {
            for (Hit h : hits(call(api, "action=query&generator=links&gplnamespace=0&gpllimit=24&pageids="
                    + hub.pageId() + SEARCH_PROPS))) {
                if (!h.hub() && (matches(h.edition().title(), query)
                        || (h.poem() && h.edition().title().contains("/")))) add(editions, h.edition());
            }
        }
        return new ArrayList<>(editions.values());
    }

    private static List<Hit> hits(JSONObject api) throws IOException {
        List<Hit> result = new ArrayList<>();
        JSONObject query = api.optJSONObject("query");
        if (query == null) return result;
        for (JSONObject p : rows(query, "pages")) {
            String title = p.optString("title");
            long id = p.optLong("pageid", -1);
            if (p.optInt("ns", -1) != 0 || p.has("missing") || p.has("redirect")
                    || id <= 0 || !validTitle(title)) continue;
            JSONObject props = p.optJSONObject("pageprops");
            boolean hub = props != null && props.has("disambiguation"), poem = false;
            for (JSONObject t : rows(p, "templates")) {
                String name = t.optString("title");
                hub |= isHubTemplate(name);
                poem |= name.equals("Template:Ppoem") || name.equals("Template:Poem");
            }
            String folded = key(title);
            if (folded.contains("dictionary") || folded.contains("encyclopaedia") || folded.contains("encyclopedia")
                    || folded.contains("reference work")) continue;
            int rank = p.optInt("index", 17);
            result.add(new Hit(new Edition(title, id), rank > 0 && rank <= 16 ? rank : 17, hub, poem));
        }
        return result;
    }

    private static String key(String s) {
        return Normalizer.normalize(s, Normalizer.Form.NFKD).toLowerCase(Locale.ROOT).replace("æ", "ae")
                .replaceAll("\\p{M}+", "").replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
    }

    private static boolean matches(String title, String query) {
        String leaf = title.substring(title.lastIndexOf('/') + 1);
        String base = leaf.replaceFirst("\\s*\\([^()]*\\)\\s*$", "").replaceFirst("\\s+\\d{1,2}$", "");
        return key(leaf).equals(query) || key(base).replace(" ", "").equals(query.replace(" ", ""));
    }

    private static void add(LinkedHashMap<Long, Edition> editions, Edition e) {
        if (editions.size() < MAX_RESULTS) editions.put(e.pageId(), e);
    }

    static Text read(Edition e, Api api) throws IOException, InterruptedException {
        if (e == null || !validTitle(e.title()) || e.pageId() <= 0) throw unavailable();
        JSONObject work = parsed(api, PARSE + "text%7C" + PROOF + "&pageid=" + e.pageId());
        if (work.optLong("pageid", -1) != e.pageId() || !e.title().equals(work.optString("title"))) throw unavailable();
        long workRevision = revision(work);
        checkNotices(work);
        String source = source(work);
        Element html = xml("<article>" + work.optString("text").replace("&nbsp;", "&#160;") + "</article>");
        List<Element> scans = marked(html, "div", "prp-pages-output");
        List<Element> poems = marked(html, "div", "ws-poem");
        poems.addAll(marked(html, "div", "poem"));
        if (poems.size() != 1 || scans.size() > 1) throw unavailable();
        Element poem = poems.get(0);
        String body = verse(poem), scan = null;
        if (!scans.isEmpty()) {
            Element pages = scans.get(0);
            if (!within(poem, pages)) throw unavailable();
            scan = scanName(source, true);
            List<Element> markers = marked(pages, "span", "pagenum");
            if (markers.isEmpty() || markers.size() > 12) throw unavailable();
            for (Element marker : markers) {
                String page = marker.getAttribute("data-page-name").replace('_', ' ');
                int slash = page.lastIndexOf('/');
                if (slash < 0 || !page.substring(0, slash).equals("Page:" + scan)
                        || number(page.substring(slash + 1)) <= 0) throw unavailable();
            }
        } else {
            // Without scan provenance, require the selected revision's own literal verse,
            // not a poem transcluded from another page carrying different rights.
            Matcher literal = LITERAL_POEM.matcher(source);
            if (!literal.find() || !body.equals(cleanLines(literal.group(1))) || literal.find()) throw unavailable();
        }

        JSONObject license = work;
        if (!licensed(work, source)) {
            // A collection's license cannot license an arbitrary subpage. Verify that the
            // selected verse actually comes from the same printed scan as the licensed book.
            int slash = e.title().indexOf('/');
            if (scan == null || slash <= 0 || hasPdNotice(work)) throw unavailable();
            String book = e.title().substring(0, slash);
            boolean linkedEdition = false;
            for (Element header : marked(html, "span", "wst-header-title-text"))
                for (Element a : elements(header, "a")) linkedEdition |= book.equals(a.getAttribute("title"));
            if (!linkedEdition) throw unavailable();
            license = parsed(api, PARSE + PROOF + "&page=" + encode(book));
            if (!book.equals(license.optString("title")) || license.optLong("pageid", -1) <= 0) throw unavailable();
            checkNotices(license);
            String bookSource = source(license);
            if (!licensed(license, bookSource) || !scan.equals(scanName(bookSource, false))) throw unavailable();
        }
        String names = contributors(html);
        String credit = e.title() + (names.isEmpty() ? "" : " — " + names)
                + ". English Wikisource contributors. Public domain (PD-old)."
                + (license == work ? "" : " Edition license: " + permalink(revision(license)));
        return new Text(body, permalink(workRevision), credit);
    }

    private static boolean validTitle(String s) {
        return s != null && !s.trim().isEmpty() && s.length() <= 255 && !s.matches("(?s).*[\\p{Cntrl}#|{}<>\\[\\]:].*");
    }

    private static boolean isHubTemplate(String name) {
        return name.equals("Template:Versions") || name.equals("Template:Disambiguation") || name.equals("Template:Disambig");
    }

    private static String source(JSONObject page) throws IOException {
        String text = page.optString("wikitext");
        if (text.isEmpty()) throw unavailable();
        return BLOCK_COMMENT.matcher(text).replaceAll("");
    }

    private static void checkNotices(JSONObject page) throws IOException {
        for (JSONObject cl : rows(page, "categories")) {
            String name = cl.optString("category").replace('_', ' ').toLowerCase(Locale.ROOT);
            if (name.contains("disambiguation") || name.equals("versions pages") || disputed(name)) throw unavailable();
        }
        for (JSONObject tl : rows(page, "templates")) {
            String title = tl.optString("title");
            if (isHubTemplate(title) || (title.startsWith("Template:")
                    && disputed(title.substring("Template:".length()).replace('_', ' ').toLowerCase(Locale.ROOT)))) throw unavailable();
        }
    }

    private static boolean disputed(String name) {
        return (name.startsWith("pd-") && !name.equals("pd-old")) || name.startsWith("cc-")
                || name.startsWith("cc ") || name.startsWith("cc0") || name.startsWith("gfdl") || RIGHTS_CONCERN.matcher(name).find();
    }

    private static boolean hasPdNotice(JSONObject page) throws IOException {
        return has(page, "categories", "category", "PD-old") || has(page, "templates", "title", "Template:PD-old");
    }

    private static boolean licensed(JSONObject page, String source) throws IOException {
        // Not the site's footer, an unrelated transcluded tag, a scoped template, or a US-only claim.
        Matcher notice = PD_OLD.matcher(source);
        if (!notice.find() || !atTopLevel(source, notice.start()) || notice.find()) return false;
        return has(page, "categories", "category", "PD-old") && has(page, "templates", "title", "Template:PD-old");
    }

    private static boolean atTopLevel(String source, int end) {
        ArrayDeque<String> scope = new ArrayDeque<>();
        Matcher tokens = WIKI_TOKENS.matcher(source).region(0, end);
        while (tokens.find()) {
            String token = tokens.group();
            if (token.equals("{{") || token.equals("[[")) scope.push(token);
            else if (token.equals("}}")) { if (!"{{".equals(scope.poll())) return false; }
            else if (token.equals("]]")) { if (!"[[".equals(scope.poll())) return false; }
            else {
                String tag = tokens.group(2).toLowerCase(Locale.ROOT);
                if (token.endsWith("/>") || tag.matches("br|hr|img|link|meta|wbr")) continue;
                if (tokens.group(1).isEmpty()) scope.push(tag);
                else if (!tag.equals(scope.poll())) return false;
            }
        }
        return scope.isEmpty();
    }

    private static boolean has(JSONObject page, String array, String field, String value) throws IOException {
        for (JSONObject row : rows(page, array)) if (value.equals(row.optString(field))) return true;
        return false;
    }

    private static String scanName(String source, boolean single) throws IOException {
        Matcher pages = PAGES.matcher(source);
        String scan = null;
        while (pages.find()) {
            Matcher index = INDEX.matcher(pages.group(1));
            if (!index.find()) throw unavailable();
            String name = (index.group(1) != null ? index.group(1) : index.group(2) != null ? index.group(2) : index.group(3))
                    .replace('_', ' ').trim();
            if (name.length() > 240 || !name.toLowerCase(Locale.ROOT).matches(".+\\.(djvu|pdf)")
                    || (scan != null && (single || !scan.equals(name)))) throw unavailable();
            scan = name;
        }
        if (scan == null) throw unavailable();
        return scan;
    }

    private static String contributors(Element html) {
        Set<String> names = new LinkedHashSet<>();
        for (Element header : marked(html, "div", "wst-header-central-cell"))
            for (Element a : elements(header, "a")) {
                String title = a.getAttribute("title");
                if (names.size() < 8 && title.startsWith("Author:") && title.length() < 160)
                    names.add(title.substring("Author:".length()));
            }
        return String.join(", ", names);
    }

    private static String verse(Element poem) throws IOException {
        StringBuilder text = new StringBuilder();
        if (hasClass(poem, "ws-poem")) {
            int count = 0;
            for (Element stanza : marked(poem, "div", "ws-poem-stanza")) {
                if (stanza.getParentNode() != poem) throw unavailable();
                if (count > 0) text.append('\n');
                List<Element> lines = marked(stanza, "span", "ws-poem-line");
                if (lines.isEmpty()) throw unavailable();
                for (Element line : lines) {
                    if (line.getParentNode() != stanza || ++count > 512) throw unavailable();
                    StringBuilder content = new StringBuilder();
                    inline(line, content, false, 0);
                    if (content.toString().trim().isEmpty()) throw unavailable();
                    text.append(content).append('\n');
                }
            }
            if (count != marked(poem, "span", "ws-poem-line").size()) throw unavailable();
        } else {
            List<Element> paragraphs = elements(poem, "p");
            if (elements(poem, "br").isEmpty() || paragraphs.isEmpty()) throw unavailable();
            for (Element p : paragraphs) {
                if (p.getParentNode() != poem) throw unavailable();
                inline(p, text, true, 0);
                text.append("\n\n");
            }
        }
        return cleanLines(text.toString());
    }

    private static String cleanLines(String text) throws IOException {
        StringBuilder result = new StringBuilder();
        boolean gap = false;
        int lines = 0;
        for (String line : text.split("\n")) {
            line = line.replaceAll("[\\s\\p{Zs}]+", " ").trim();
            if (line.isEmpty()) { gap = true; continue; }
            if (line.length() > 900 || ++lines > 512 || result.length() + line.length() > 32000) throw unavailable();
            if (result.length() > 0) result.append(gap ? "\n\n" : "\n");
            result.append(line);
            gap = false;
        }
        if (lines < 2) throw unavailable();
        return result.toString();
    }

    private static void inline(Element parent, StringBuilder out, boolean breaks, int depth) throws IOException {
        if (depth > 24) throw unavailable();
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n.getNodeType() == Node.TEXT_NODE) {
                out.append(n.getNodeValue().replace('\r', ' ').replace('\n', ' '));
            } else if (n instanceof Element e) {
                String tag = e.getTagName();
                if (tag.equals("style") || tag.equals("link") || hasClass(e, "ws-poem-break") || hasClass(e, "pagenum")) continue;
                if (tag.equals("br") && breaks) { out.append('\n'); continue; }
                if (hasClass(e, "wst-gap") || hasClass(e, "ws-poem-indent")) { out.append(' '); continue; }
                if (e.hasAttribute("hidden") || e.getAttribute("aria-hidden").equalsIgnoreCase("true")
                        || e.getAttribute("style").toLowerCase(Locale.ROOT).matches("(?s).*(?:display|visibility|opacity)\\s*:.*")) throw unavailable();
                if (tag.equals("span") && !e.getAttribute("class").matches("(?:|smallcaps|wst-uppercase|wst-lowercase)")) throw unavailable();
                if (!tag.matches("span|i|em|b|strong|u|small")) throw unavailable();
                inline(e, out, breaks, depth + 1);
            }
        }
    }

    private static boolean within(Node node, Node ancestor) {
        for (; node != null; node = node.getParentNode()) if (node == ancestor) return true;
        return false;
    }

    private static boolean hasClass(Element e, String name) {
        return (" " + e.getAttribute("class") + " ").contains(" " + name + " ");
    }

    private static List<Element> marked(Element root, String tag, String name) {
        List<Element> found = new ArrayList<>();
        for (Element e : elements(root, tag)) if (hasClass(e, name)) found.add(e);
        return found;
    }

    private static List<Element> elements(Element root, String tag) {
        List<Element> found = new ArrayList<>();
        NodeList nodes = root.getElementsByTagName(tag);
        for (int i = 0, size = nodes.getLength(); i < size; i++) found.add((Element)nodes.item(i));
        return found;
    }

    private static long number(String s) {
        try { return Long.parseLong(s); } catch (NumberFormatException ignored) { return -1; }
    }

    private static long revision(JSONObject page) throws IOException {
        long id = page.optLong("revid", -1);
        if (id <= 0) throw unavailable();
        return id;
    }

    private static String permalink(long revision) { return BASE + "index.php?oldid=" + revision; }
    private static String encode(String s) throws IOException { return URLEncoder.encode(s, "UTF-8"); }

    private static IOException unavailable() {
        return new IOException("No unambiguous, verified public-domain verse was available for this edition.");
    }

    private static JSONObject call(Api api, String params) throws IOException, InterruptedException {
        JSONObject root = api.get(params);
        if (root == null || root.has("error")) throw new IOException("English Wikisource could not complete this request.");
        return root;
    }

    private static JSONObject parsed(Api api, String params) throws IOException, InterruptedException {
        JSONObject page = call(api, params).optJSONObject("parse");
        if (page == null || page.optJSONArray("categories") == null || page.optJSONArray("templates") == null) throw unavailable();
        return page;
    }

    private static List<JSONObject> rows(JSONObject object, String key) throws IOException {
        List<JSONObject> result = new ArrayList<>();
        JSONArray array = object.optJSONArray(key);
        for (int i = 0; array != null && i < array.length(); i++) {
            JSONObject row = array.optJSONObject(i);
            if (row == null) throw unavailable();
            result.add(row);
        }
        return result;
    }

    private static Element xml(String s) throws IOException {
        if (s.length() > MAX_BYTES || s.contains("<!DOCTYPE") || s.contains("<!ENTITY")) throw unavailable();
        try {
            DocumentBuilder builder = DocumentBuilderFactory.newInstance().newDocumentBuilder();
            builder.setEntityResolver((publicId, systemId) -> { throw new SAXException("External entity"); });
            builder.setErrorHandler(new DefaultHandler());
            return builder.parse(new InputSource(new StringReader(s))).getDocumentElement();
        } catch (ParserConfigurationException | SAXException ex) { throw unavailable(); }
    }

    private static JSONObject get(String query) throws IOException, InterruptedException {
        waitForSlot();
        return CatalogHttp.get(BASE + "api.php?format=json&formatversion=2&" + query, MAX_BYTES);
    }

    private static synchronized void waitForSlot() throws InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        if (lastRequestNs != 0) {
            long wait = TimeUnit.MILLISECONDS.toNanos(500) - (System.nanoTime() - lastRequestNs);
            if (wait > 0) TimeUnit.NANOSECONDS.sleep(wait);
        }
        lastRequestNs = System.nanoTime();
    }
}
