package fm.akula.player;

import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;

final class SongInfo {
    private final MainActivity app;
    private final Ui ui;
    private final TrackCredits credits;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private AlertDialog dialog;
    private LinearLayout body;
    private ScrollView scroll;
    private Track track;
    private Future<?> pending;
    private int generation;
    private boolean closed;

    SongInfo(MainActivity app, Ui ui, TrackCredits credits) {
        this.app = app;
        this.ui = ui;
        this.credits = credits;
    }

    void show(Track selected) {
        if (closed) return;
        if (dialog != null) dialog.dismiss();
        track = selected;
        body = ui.col();
        body.setFocusableInTouchMode(true); ui.pad(body, 20, 12);
        scroll = new ScrollView(app);
        scroll.addView(body);
        AlertDialog panel = new AlertDialog.Builder(app).setTitle("Song info & lyrics")
                .setView(scroll).setNegativeButton("Close", null).create();
        dialog = panel;
        panel.setOnDismissListener(d -> {
            if (dialog == panel) {
                cancel();
                dialog = null; body = null; scroll = null; track = null;
            }
        });
        details();
        panel.show();
    }

    private void cancel() {
        generation++;
        if (pending != null) { pending.cancel(true); pending = null; }
    }
    private void page(String source, String title) {
        cancel();
        body.removeAllViews(); body.setAccessibilityPaneTitle(title);
        body.addView(ui.eyebrow(source));
        ui.gap(body, 4);
        TextView heading = ui.text(title, 23, Ui.INK);
        heading.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        heading.setAccessibilityHeading(true);
        body.addView(heading); ui.gap(body, 6);
        body.requestFocus(); scroll.scrollTo(0, 0);
    }
    private void note(String copy) {
        TextView text = ui.text(copy, 15, Ui.SOFT);
        body.addView(text); ui.gap(body, 8);
    }
    private void button(String text, boolean primary, Runnable action) {
        Button button = ui.pill(text, primary, action);
        button.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        body.addView(button); ui.gap(body, 5);
    }
    private EditText field(String label, String value) {
        body.addView(ui.text(label, 13, Ui.SOFT));
        EditText field = ui.field(label); field.setText(value);
        body.addView(field);
        ui.gap(body, 8);
        return field;
    }
    private void details() {
        String recordingId = credits.recordingId(track);
        boolean matched = !recordingId.isEmpty();
        boolean apple = recordingId.startsWith("itunes:");
        page(matched ? apple ? "APPLE MUSIC MATCH" : "MUSICBRAINZ MATCH" : "ON DEVICE", track.title());
        note(track.artist() + "\n" + track.album() + (track.duration() > 0 ? "  \u00b7  " + Track.time(track.duration()) : ""));
        button("Lyrics", true, this::lyrics);
        button(matched ? "Change recording" : "Find recording", false, this::find);
        if (matched) {
            if (apple) button("View recording on Apple Music", false, () ->
                    open(Uri.parse("https://music.apple.com/song").buildUpon().appendPath(recordingId.substring(7)).build()));
            else button("View recording on MusicBrainz", false, () ->
                    open(Uri.parse("https://musicbrainz.org/recording").buildUpon().appendPath(recordingId).build()));
            button("Use original file details", false, () -> {
                page("LOCAL LIBRARY", "Remove this match?");
                note("This restores the device details in Songs and keeps this file out of automatic matching. "
                        + "You can still choose a recording manually. Audio and playlists are not changed.");
                button("Restore file details", true, () -> persist(null));
                button("Keep match", false, this::details);
            });
        }
    }
    private String titleQuery() {
        return track.title().replaceFirst("(?i)\\.(?:mp3|m4a|aac|ogg|opus|flac|wav|wma|aiff?)$", "").trim();
    }
    private void find() {
        page("MUSICBRAINZ", "Find this recording");
        note("Search sends only the title and artist you enter to MusicBrainz. Nothing is changed until you choose a match.");
        EditText title = field("Song title", titleQuery());
        EditText artist = field("Artist (optional)", track.artist().equalsIgnoreCase("Unknown artist") ? "" : track.artist());
        button("Search MusicBrainz", true, () -> {
            String name = title.getText().toString().trim(), by = artist.getText().toString().trim();
            if (name.isEmpty()) { title.setError("Enter a song title."); return; }
            load("Searching MusicBrainz", () -> MusicBrainz.search(name, by), this::matches, this::find);
        });
        button("Back to song", false, this::details);
    }
    private void matches(List<MusicBrainz.Match> found) {
        page("MUSICBRAINZ", found.isEmpty() ? "No matching recordings" : "Choose the recording");
        if (found.isEmpty()) note("Try a shorter title or leave the artist blank. Your library has not changed.");
        else {
            note("Check the artist, release and duration. Live versions and compilations can share the same song title.");
            List<MusicBrainz.Match> ordered = new ArrayList<>(found);
            ordered.sort(Comparator.comparing((MusicBrainz.Match m) -> !m.album().equalsIgnoreCase(track.album()))
                    .thenComparing(m -> track.duration() > 0 && m.durationMs() > 0 && Math.abs(m.durationMs() - track.duration()) > 8000));
            for (MusicBrainz.Match match : ordered) {
                button(match.title() + "\n" + match.artist() + "  \u00b7  " + release(match)
                        + (match.durationMs() > 0 ? "  \u00b7  " + Track.time(match.durationMs()) : ""), false, () -> {
                    page("CONFIRM MATCH", match.title());
                    note(match.artist() + "\n" + release(match) + "\n\nUse these credits in Library, Playlists and Now Playing. "
                            + "The file stays unchanged, and you can undo the match.");
                    button("Use this recording", true, () -> persist(match));
                    button("Back to matches", false, () -> matches(found));
                });
            }
        }
        button("Edit search", false, this::find);
    }
    private static String release(MusicBrainz.Match match) {
        return match.album().isEmpty() ? "Release not listed" : match.album();
    }
    private void persist(MusicBrainz.Match match) {
        Track selected = track;
        load("Updating local credits", () -> {
            if (match == null) credits.clear(selected); else credits.save(selected, match);
            // A committed change must refresh the library even if the sheet closed during the write.
            app.runOnUiThread(() -> { if (!closed) app.refresh(); });
            return match == null ? "Original file details restored." : "Recording credits updated.";
        }, message -> { dialog.dismiss(); app.message(message); }, this::details);
    }
    private void lyrics() {
        page("LYRICS", track.title());
        Track selected = track;
        button("Read lyrics from file", false, () -> load("Reading embedded lyrics",
                () -> FileLyrics.read(app.getApplicationContext(), selected.uri()), text -> {
                    page("FROM YOUR FILE", selected.title());
                    if (text.isEmpty()) note("No supported lyrics tag was found. You can still look for an online edition.");
                    else verse(text);
                    button("Back to lyrics", false, this::lyrics);
                }, this::lyrics));
        note("Read an available public-domain edition from English Wikisource. A historical text can differ from a recorded version.");
        EditText title = field("Title to send to Wikisource", titleQuery());
        button("Find lyrics on Wikisource", true, () -> {
            String search = title.getText().toString().trim();
            if (search.isEmpty()) { title.setError("Enter a title."); return; }
            load("Looking for editions", () -> PublicLyrics.search(search), this::editions, this::lyrics);
        });
        String recordingId = credits.recordingId(track);
        if (recordingId.isEmpty() || recordingId.startsWith("itunes:")) {
            note("For other lyrics pages listed by MusicBrainz, select a MusicBrainz recording.");
            button("Find recording", false, this::find);
        } else {
            button("Find linked lyrics pages", false, () -> load("Checking MusicBrainz lyrics links",
                    () -> MusicBrainz.lyricsLinks(recordingId), links -> {
                        page("MUSICBRAINZ", links.isEmpty() ? "No lyrics link listed" : "Lyrics sources");
                        note(links.isEmpty() ? "MusicBrainz has no linked lyrics page for this recording."
                                : "Choose a source to read the lyrics on its own website.");
                        for (Uri link : links) button(link.getHost() + "\n" + link.getPath(), false, () -> open(link));
                        button("Back to lyrics", false, this::lyrics);
                    }, this::lyrics));
        }
        button("Back to song", false, this::details);
    }
    private void editions(List<PublicLyrics.Edition> all) {
        page("WIKISOURCE", all.isEmpty() ? "No matching editions" : "Choose an edition");
        note(all.isEmpty() ? "There may be no public-domain text for this song. You can try another title."
                : "Select the work you want to read. Only editions with verified rights and identifiable verse can be displayed.");
        for (PublicLyrics.Edition edition : all) button(edition.title(), false, () ->
                load("Reading selected edition", () -> PublicLyrics.read(edition), text -> {
                    page("WIKISOURCE", edition.title());
                    note(text.credit());
                    verse(text.body());
                    button("Open source edition", false, () -> open(Uri.parse(text.sourceUrl())));
                    button("Back to editions", false, () -> editions(all));
                }, () -> editions(all)));
        button("Edit lyrics search", false, this::lyrics);
    }
    private void verse(String text) {
        TextView verse = ui.text(text, 17, Ui.INK);
        verse.setLineSpacing(ui.dp(3), 1f); verse.setTextIsSelectable(true);
        body.addView(verse); ui.gap(body, 12);
    }
    @FunctionalInterface private interface Job<T> { T run() throws IOException, InterruptedException; }
    private <T> void load(String title, Job<T> job, Consumer<T> done, Runnable back) {
        page("SONG INFO", title);
        note("Please wait\u2026");
        int ticket = generation;
        pending = io.submit(() -> {
            try {
                T result = job.run();
                app.runOnUiThread(() -> { if (active(ticket)) done.accept(result); });
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                failure(ticket, "The request was interrupted.", back);
            } catch (IOException | SecurityException | IllegalArgumentException e) {
                failure(ticket, e.getMessage() == null ? "The request could not be completed." : e.getMessage(), back);
            }
        });
    }
    private boolean active(int ticket) { return !closed && dialog != null && generation == ticket; }
    private void failure(int ticket, String message, Runnable back) {
        app.runOnUiThread(() -> {
            if (!active(ticket)) return;
            page("SONG INFO", "Could not complete the request");
            note(message); button("Go back", false, back);
        });
    }
    private void open(Uri link) {
        if (!"https".equals(link.getScheme()) || link.getHost() == null || link.getUserInfo() != null) {
            app.message("This source did not provide a valid HTTPS link."); return;
        }
        try { app.startActivity(new Intent(Intent.ACTION_VIEW, link)); }
        catch (ActivityNotFoundException e) { app.message("No app is available to open this source."); }
    }
    void close() {
        closed = true; cancel();
        if (dialog != null) dialog.dismiss();
        io.shutdownNow();
    }
}
