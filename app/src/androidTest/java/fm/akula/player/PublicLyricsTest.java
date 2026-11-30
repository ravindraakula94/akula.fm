package fm.akula.player;

import static org.junit.Assert.*;
import java.io.IOException;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

public class PublicLyricsTest {
    private static final PublicLyrics.Edition EDITION = new PublicLyrics.Edition("Paper Book/Clockwork Kite", 23);
    private static final String SCAN = "<pages index=\"Paper Book.djvu\" from=2 to=2 />";
    private static final String LINES = """
            <div class="ws-poem"><div class="ws-poem-stanza">
            <span class="ws-poem-line">A copper kite leans toward dawn.<span class="ws-poem-break"><br/></span></span>
            <span class="ws-poem-line"><style>.ignored {margin:0}</style>My paper compass clicks.</span></div>
            <div class="ws-poem-stanza"><span class="ws-poem-line">Two windows keep the sky.</span></div></div>
            """;

    @Test public void searchOffersEditionsNotHubsAndFollowsOnlyTheExactVersionsPage() throws Exception {
        JSONObject hub = new JSONObject("""
                {"query":{"pages":[
                {"pageid":10,"ns":0,"title":"Clockwork Kite","templates":[{"title":"Template:Versions"}]},
                {"pageid":11,"ns":0,"title":"Dictionary of Fixtures/Clockwork Kite"},
                {"pageid":12,"ns":0,"title":"On the history of the Clockwork Kite"}]}}
                """);
        JSONObject links = new JSONObject("""
                {"query":{"pages":[
                {"pageid":23,"ns":0,"title":"Paper Book/Clockwork Kite"},
                {"pageid":24,"ns":0,"title":"Collected Paper/The Ticking Flyer","templates":[{"title":"Template:Ppoem"}]},
                {"pageid":25,"ns":0,"title":"Collected Paper"},
                {"pageid":26,"ns":0,"title":"Clockwork Kite (index)","pageprops":{"disambiguation":""}}]}}
                """);
        int[] calls = {0};
        List<PublicLyrics.Edition> choices = PublicLyrics.search("Clockwork Kite", query -> {
            calls[0]++;
            if (query.contains("generator=search")) return hub;
            assertTrue(query.contains("generator=links") && query.contains("pageids=10&"));
            return links;
        });
        assertEquals(2, calls[0]);
        assertEquals(2, choices.size());
        assertEquals(EDITION, choices.get(0));
        assertEquals(24, choices.get(1).pageId());
    }

    @Test public void returnsOnlySelectedScanVerseIncludingItsStanzasCreditAndRevision() throws Exception {
        JSONObject selected = selected(LINES);
        JSONObject book = page("Paper Book", 10, 87, SCAN + "\n{{PD-old}}\n", "", true);
        PublicLyrics.Text text = PublicLyrics.read(EDITION, q -> q.contains("pageid=23") ? selected : book);
        assertEquals("A copper kite leans toward dawn.\nMy paper compass clicks.\n\nTwo windows keep the sky.", text.body());
        assertEquals("https://en.wikisource.org/w/index.php?oldid=99", text.sourceUrl());
        assertTrue(text.credit().contains("L. Example") && text.credit().contains("PD-old")
                && text.credit().contains("https://en.wikisource.org/w/index.php?oldid=87"));
    }

    @Test public void refusesUnprovenRightsMismatchedScansAmbiguousVerseAndChangedEditions() throws Exception {
        JSONObject book = page("Paper Book", 10, 87, SCAN + "\n{{PD-old}}", "", true);
        rejected(selected(LINES), page("Paper Book", 10, 87, SCAN, "", false));
        rejected(selected(LINES), page("Paper Book", 10, 87, SCAN + "\n<!--\n{{PD-old}}\n-->", "", true));
        rejected(selected(LINES), page("Paper Book", 10, 87, SCAN + "\n<ref>\n{{PD-old}}\n</ref>", "", true));
        rejected(selected(LINES), page("Paper Book", 10, 87, SCAN.replace("Paper", "Other") + "\n{{PD-old}}", "", true));
        rejected(selected(LINES + LINES), book);
        JSONObject flagged = selected(LINES);
        flagged.getJSONObject("parse").getJSONArray("categories").put(new JSONObject().put("category", "Possible_copyright_violations"));
        rejected(flagged, book);
        JSONObject moved = selected(LINES);
        moved.getJSONObject("parse").put("title", "Paper Book/Another Edition");
        rejected(moved, book);
    }

    @Test public void readsLiteralLicensedPoemBreaksButRejectsProseTransclusionsAndScopedRights() throws Exception {
        String html = "<div><p>Not verse.</p><div class=\"poem\"><p>Glass lifts.<br/>The lantern turns.</p></div></div>";
        String source = "<poem>Glass lifts.\nThe lantern turns.</poem>\n{{PD-old}}";
        JSONObject poem = page(EDITION.title(), 23, 99, source, html, true);
        assertEquals("Glass lifts.\nThe lantern turns.", PublicLyrics.read(EDITION, q -> poem).body());
        rejected(page(EDITION.title(), 23, 99, source, "<p>Not marked as verse.</p>", true), poem);
        rejected(page(EDITION.title(), 23, 99, "<poem>{{:Other work}}</poem>\n{{PD-old}}", html, true), poem);
        rejected(page(EDITION.title(), 23, 99, source, html, false), poem);
        rejected(page(EDITION.title(), 23, 99, source.replace("{{PD-old}}", "{{PD-old|license scope=one verse}}"),
                html, true), poem);
    }

    private static JSONObject selected(String verse) throws Exception {
        String html = """
                <div class="wst-header-central-cell"><span class="wst-header-title-text"><a title="Paper Book">Book</a></span>
                <a title="Author:L. Example">L. Example</a></div>
                <div class="prp-pages-output"><span class="pagenum" data-page-name="Page:Paper Book.djvu/2">2</span>
                <p>A heading that is not verse.</p>
                """ + verse + "</div>";
        return page(EDITION.title(), 23, 99, SCAN, html, false);
    }

    private static JSONObject page(String title, long id, long revision, String wiki, String html, boolean pd) throws Exception {
        JSONArray categories = new JSONArray(), templates = new JSONArray();
        if (pd) {
            categories.put(new JSONObject().put("category", "PD-old"));
            templates.put(new JSONObject().put("title", "Template:PD-old"));
        }
        JSONObject page = new JSONObject().put("title", title).put("pageid", id).put("revid", revision)
                .put("wikitext", wiki).put("text", html).put("categories", categories).put("templates", templates);
        return new JSONObject().put("parse", page);
    }

    private static void rejected(JSONObject selected, JSONObject book) throws Exception {
        try {
            PublicLyrics.read(EDITION, q -> q.contains("pageid=") ? selected : book);
            fail("Uncertain edition accepted");
        } catch (IOException expected) { assertNotNull(expected.getMessage()); }
    }
}
