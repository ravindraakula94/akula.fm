package fm.akula.player;

import android.app.Dialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Inspects automatic lookup diagnostics and resolves ambiguous or untagged song credits and lyrics. */
final class TrackDetailsDialog {
    private final MainActivity app;
    private final Ui ui;
    private final TrackCredits credits;
    private final AutoLibrary autoLibrary;
    private final ExecutorService io = Executors.newFixedThreadPool(2);
    private Ui.Card card;
    private Dialog activePreview;
    private TextView summaryStatus, actionNotice, searchStatus, lyricsStatus, lyricsPreview, lyricsSearchStatus;
    private LinearLayout matchesBox, logContainer, searchPanel, searchResults, manualPanel;
    private LinearLayout lyricsActions, lyricsMatchesBox, lyricsLogContainer, lyricsSearchPanel, lyricsSearchResults;
    private Button searchToggle, manualToggle, lyricsSearchToggle;
    private Future<?> searchTask, lyricsSearchTask;
    private ThumbnailPicker thumbnailPicker;
    private LinearLayout coverRetry;
    private boolean closed, busy, searchOpen, manualOpen, lyricsSearchOpen;

    TrackDetailsDialog(MainActivity app, Ui ui, TrackCredits credits, AutoLibrary autoLibrary) {
        this.app = app;
        this.ui = ui;
        this.credits = credits;
        this.autoLibrary = autoLibrary;
    }

    void show(Track track) {
        Track current = track;
        TrackCredits.State state = credits.state(current);
        if (state == null && current != null) {
            Track latest = app.trackFor(current.uri().toString());
            if (latest != null) {
                current = latest;
                state = credits.state(current);
            }
        }
        if (state == null) {
            app.message("This song changed. Try opening Song details again.");
            io.shutdownNow();
            return;
        }
        Track target = current;
        TrackCredits.State initial = state;
        card = ui.card("SONG DETAILS", initial.shown().title());
        card.dialog.setOnDismissListener(d -> {
            closed = true;
            if (activePreview != null && activePreview.isShowing()) activePreview.dismiss();
            if (searchTask != null) searchTask.cancel(true);
            if (lyricsSearchTask != null) lyricsSearchTask.cancel(true);
            if (thumbnailPicker != null) thumbnailPicker.close();
            io.shutdownNow();
        });
        LinearLayout body = card.body;
        addSummarySection(body, target, initial);
        ui.gap(body, 14);
        addMatchesSection(body, target, initial);
        ui.gap(body, 14);
        addSearchSection(body, target, initial);
        ui.gap(body, 10);
        addManualEditSection(body, target, initial);
        ui.gap(body, 18);
        addLyricsSection(body, target, initial);
        ui.gap(body, 18);
        addCoverSection(body, target, initial);
        card.action("Close", false, null);
        card.show();
        Window window = card.dialog.getWindow();
        if (window != null) window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        loadReport(target, initial);
        if (!initial.shownInfo().recordingId().isEmpty()) loadLyrics(target, initial);
    }

    private void addSummarySection(LinearLayout body, Track target, TrackCredits.State state) {
        LinearLayout block = ui.block(14);
        Track shown = state.shown();
        String artist = Library.credit(shown.artist());
        String album = Library.albumName(shown.album());
        TextView title = ui.text(shown.title(), 16, Ui.INK);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        block.addView(title);
        ui.gap(block, 3);
        block.addView(ui.text(artist.isEmpty() ? "Artist not tagged" : artist, 14, Ui.SOFT));
        String meta = (album.isEmpty() ? "Album not set" : album)
                + (shown.duration() > 0 ? "  \u00b7  " + Track.time(shown.duration()) : "");
        block.addView(ui.text(meta, 13, Ui.SOFT));
        ui.gap(block, 6);
        summaryStatus = ui.text(initialStatus(state), 13, state.hasOverride() ? Ui.MINT : Ui.SOFT);
        block.addView(summaryStatus);

        boolean showUseFileTags = state.hasOverride();
        boolean showRetry = !TrackCredits.ORIGIN_AUTOMATIC.equals(state.origin());
        if (showUseFileTags || showRetry) {
            ui.gap(block, 10);
            if (showUseFileTags && showRetry) {
                Button reset = subtlePill("Use file tags", () -> useFileTags(target));
                Button retry = subtlePill("Retry auto-lookup", () -> retryLookup(target, state));
                block.addView(ui.pills(reset, retry));
            } else if (showUseFileTags) {
                block.addView(ui.pills(subtlePill("Use file tags", () -> useFileTags(target))));
            } else {
                block.addView(ui.pills(subtlePill("Retry auto-lookup", () -> retryLookup(target, state))));
            }
        }
        actionNotice = ui.text("", 13, Ui.MINT);
        actionNotice.setVisibility(View.GONE);
        actionNotice.setPadding(0, ui.dp(8), 0, 0);
        block.addView(actionNotice);
        body.addView(block);
    }

    private void addMatchesSection(LinearLayout body, Track target, TrackCredits.State state) {
        body.addView(ui.eyebrow("SUGGESTED MATCHES"));
        ui.gap(body, 6);
        matchesBox = ui.col();
        matchesBox.addView(ui.text("Loading lookup details...", 13, Ui.SOFT));
        body.addView(matchesBox);
        logContainer = ui.col();
        logContainer.setVisibility(View.GONE);
        body.addView(logContainer);
    }

    private void addSearchSection(LinearLayout body, Track target, TrackCredits.State state) {
        searchToggle = sectionToggle("Search Apple catalog", false, () -> setSearchOpen(!searchOpen));
        body.addView(searchToggle, Ui.MATCH, Ui.WRAP);
        searchPanel = ui.block(14);
        searchPanel.setVisibility(View.GONE);
        String prefill = RecordingMatcher.suggestedQuery(state.raw(), state.rawInfo());
        EditText queryInput = ui.field("Song title or artist");
        queryInput.setText(prefill);
        queryInput.setBackground(inputBackground());
        queryInput.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        Button runSearch = ui.pill("Search", true, () -> runCatalogSearch(target, queryInput));
        queryInput.setOnEditorActionListener((v, action, event) -> {
            if (action == EditorInfo.IME_ACTION_SEARCH || action == EditorInfo.IME_ACTION_DONE) {
                runCatalogSearch(target, queryInput);
                return true;
            }
            return false;
        });
        if (ui.largeType()) {
            searchPanel.addView(queryInput, Ui.MATCH, Ui.WRAP);
            ui.gap(searchPanel, 8);
            searchPanel.addView(runSearch, Ui.MATCH, Ui.WRAP);
        } else {
            LinearLayout bar = ui.row();
            ui.grow(bar, queryInput);
            LinearLayout.LayoutParams btnParams = new LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP);
            btnParams.setMarginStart(ui.dp(8));
            bar.addView(runSearch, btnParams);
            searchPanel.addView(bar, Ui.MATCH, Ui.WRAP);
        }
        searchStatus = ui.text("Search Apple's catalog when automatic lookup didn't find a fit.", 13, Ui.SOFT);
        searchStatus.setPadding(ui.dp(2), ui.dp(8), ui.dp(2), 0);
        searchPanel.addView(searchStatus);
        searchResults = ui.col();
        searchPanel.addView(searchResults);
        LinearLayout.LayoutParams panelLp = new LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP);
        panelLp.topMargin = ui.dp(6);
        body.addView(searchPanel, panelLp);
    }

    private void addManualEditSection(LinearLayout body, Track target, TrackCredits.State state) {
        manualToggle = sectionToggle("Edit manually", false, () -> setManualOpen(!manualOpen));
        body.addView(manualToggle, Ui.MATCH, Ui.WRAP);
        manualPanel = ui.block(14);
        manualPanel.setVisibility(View.GONE);
        Track shown = state.shown();
        manualPanel.addView(ui.text("Title", 12, Ui.SOFT));
        ui.gap(manualPanel, 4);
        EditText titleInput = ui.field("Song title");
        titleInput.setText(shown.title());
        titleInput.setBackground(inputBackground());
        manualPanel.addView(titleInput, Ui.MATCH, Ui.WRAP);
        ui.gap(manualPanel, 10);
        manualPanel.addView(ui.text("Artist", 12, Ui.SOFT));
        ui.gap(manualPanel, 4);
        EditText artistInput = ui.field("Artist (separate multiple with , or &)");
        artistInput.setText(Library.credit(shown.artist()));
        artistInput.setBackground(inputBackground());
        manualPanel.addView(artistInput, Ui.MATCH, Ui.WRAP);
        ui.gap(manualPanel, 10);
        manualPanel.addView(ui.text("Album", 12, Ui.SOFT));
        ui.gap(manualPanel, 4);
        EditText albumInput = ui.field("Album or film");
        albumInput.setText(Library.albumName(shown.album()));
        albumInput.setBackground(inputBackground());
        albumInput.setImeOptions(EditorInfo.IME_ACTION_DONE);
        manualPanel.addView(albumInput, Ui.MATCH, Ui.WRAP);
        ui.gap(manualPanel, 8);
        manualPanel.addView(ui.text("Saved in akula.fm only. Audio files are not modified.", 12, Ui.SOFT));
        ui.gap(manualPanel, 10);
        Button save = ui.pill("Save", true, () -> saveManual(target, titleInput, artistInput, albumInput));
        manualPanel.addView(save, Ui.MATCH, Ui.WRAP);
        LinearLayout.LayoutParams panelLp = new LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP);
        panelLp.topMargin = ui.dp(6);
        body.addView(manualPanel, panelLp);
    }

    private void addLyricsSection(LinearLayout body, Track target, TrackCredits.State state) {
        body.addView(ui.eyebrow("LYRICS"));
        ui.gap(body, 6);
        String recordingId = state.shownInfo().recordingId();
        LinearLayout block = ui.block(14);
        lyricsStatus = ui.text(recordingId.isEmpty()
                ? "Waiting for artist & album match. Pick a match or edit details above to enable lyrics."
                : "Loading lyrics status...", 13, Ui.SOFT);
        block.addView(lyricsStatus);

        lyricsPreview = ui.text("", 13, Ui.INK);
        lyricsPreview.setMaxLines(3);
        lyricsPreview.setEllipsize(TextUtils.TruncateAt.END);
        lyricsPreview.setLineSpacing(0, 1.25f);
        lyricsPreview.setPadding(0, ui.dp(8), 0, 0);
        lyricsPreview.setVisibility(View.GONE);
        block.addView(lyricsPreview);

        lyricsActions = ui.col();
        lyricsActions.setVisibility(View.GONE);
        block.addView(lyricsActions);
        body.addView(block);

        if (recordingId.isEmpty()) return;

        lyricsMatchesBox = ui.col();
        lyricsMatchesBox.setVisibility(View.GONE);
        LinearLayout.LayoutParams matchesLp = new LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP);
        matchesLp.topMargin = ui.dp(10);
        body.addView(lyricsMatchesBox, matchesLp);

        lyricsLogContainer = ui.col();
        lyricsLogContainer.setVisibility(View.GONE);
        body.addView(lyricsLogContainer);

        ui.gap(body, 10);
        lyricsSearchToggle = sectionToggle("Search LRCLIB", false, () -> setLyricsSearchOpen(!lyricsSearchOpen));
        body.addView(lyricsSearchToggle, Ui.MATCH, Ui.WRAP);
        lyricsSearchPanel = ui.block(14);
        lyricsSearchPanel.setVisibility(View.GONE);
        Track shown = state.shown();
        lyricsSearchPanel.addView(ui.text("Title", 12, Ui.SOFT));
        ui.gap(lyricsSearchPanel, 4);
        EditText titleInput = ui.field("Song title");
        titleInput.setText(shown.title());
        titleInput.setBackground(inputBackground());
        lyricsSearchPanel.addView(titleInput, Ui.MATCH, Ui.WRAP);
        ui.gap(lyricsSearchPanel, 8);
        lyricsSearchPanel.addView(ui.text("Artist", 12, Ui.SOFT));
        ui.gap(lyricsSearchPanel, 4);
        EditText artistInput = ui.field("Artist (optional)");
        artistInput.setText(Library.credit(shown.artist()));
        artistInput.setBackground(inputBackground());
        lyricsSearchPanel.addView(artistInput, Ui.MATCH, Ui.WRAP);
        ui.gap(lyricsSearchPanel, 8);
        lyricsSearchPanel.addView(ui.text("Album (optional)", 12, Ui.SOFT));
        ui.gap(lyricsSearchPanel, 4);
        EditText albumInput = ui.field("Album (clear to search wider)");
        albumInput.setText(Library.albumName(shown.album()));
        albumInput.setBackground(inputBackground());
        albumInput.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        albumInput.setOnEditorActionListener((v, action, event) -> {
            if (action == EditorInfo.IME_ACTION_SEARCH || action == EditorInfo.IME_ACTION_DONE) {
                runLyricsSearch(target, state, titleInput, artistInput, albumInput);
                return true;
            }
            return false;
        });
        lyricsSearchPanel.addView(albumInput, Ui.MATCH, Ui.WRAP);
        ui.gap(lyricsSearchPanel, 10);
        Button runSearch = ui.pill("Search", true, () -> runLyricsSearch(target, state, titleInput, artistInput, albumInput));
        lyricsSearchPanel.addView(runSearch, Ui.MATCH, Ui.WRAP);
        lyricsSearchStatus = ui.text("Search LRCLIB when automatic lyrics lookup missed or picked a different edit.", 13, Ui.SOFT);
        lyricsSearchStatus.setPadding(ui.dp(2), ui.dp(8), ui.dp(2), 0);
        lyricsSearchPanel.addView(lyricsSearchStatus);
        lyricsSearchResults = ui.col();
        lyricsSearchPanel.addView(lyricsSearchResults);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP);
        lp.topMargin = ui.dp(6);
        body.addView(lyricsSearchPanel, lp);
    }

    private void addCoverSection(LinearLayout body, Track target, TrackCredits.State state) {
        body.addView(ui.eyebrow("COVER"));
        ui.gap(body, 6);
        body.addView(ui.text("Tap a thumbnail to set the cover. If the song is in use, the file updates after playback.", 13, Ui.SOFT));
        ui.gap(body, 8);
        coverRetry = ui.col();
        body.addView(coverRetry);
        showCoverRetry(target);
        thumbnailPicker = new ThumbnailPicker(ui, state.shown(), (video, cover) -> saveCover(target, cover));
        body.addView(thumbnailPicker.view(), Ui.MATCH, Ui.WRAP);
    }

    private void showCoverRetry(Track target) {
        String problem = PendingCovers.problem(app, target.uri());
        if (problem.isEmpty()) return;
        coverRetry.addView(ui.text("Cover saved in the app only. " + problem, 13, Ui.SOFT));
        coverRetry.addView(ui.pill("Retry embedding", false, () -> saveCover(target, null)));
    }

    private void saveCover(Track target, Artwork.Cover cover) {
        if (closed || app.isDestroyed() || thumbnailPicker == null) return;
        coverRetry.removeAllViews();
        thumbnailPicker.setBusy(true, "Embedding cover\u2026");
        app.embedTrackCover(target, cover, outcome -> {
            if (closed || app.isDestroyed() || thumbnailPicker == null) return;
            if (outcome.status() != CoverEmbedder.Status.NEEDS_CONSENT) showCoverRetry(target);
            thumbnailPicker.finishEmbed(outcome);
        });
    }

    private void loadLyrics(Track target, TrackCredits.State state) {
        String recordingId = state.shownInfo().recordingId();
        if (recordingId.isEmpty()) return;
        io.execute(() -> {
            Library.Source source = state.rawInfo().source();
            AutoLibrary.SavedLyrics saved = autoLibrary.savedLyrics(state.raw(), source, recordingId, state.shown());
            AutoLyrics.Report report = autoLibrary.lyricsReport(state.raw(), source, recordingId, state.shown());
            app.runOnUiThread(() -> {
                if (closed || app.isDestroyed()) return;
                renderLyrics(target, state, saved, report);
            });
        });
    }

    private void renderLyrics(Track target, TrackCredits.State state, AutoLibrary.SavedLyrics saved, AutoLyrics.Report report) {
        lyricsStatus.setText(lyricsStatusText(saved, report));
        lyricsStatus.setTextColor(saved != null ? Ui.MINT : Ui.SOFT);

        if (saved != null && saved.text() != null && !saved.text().body().trim().isEmpty()) {
            String preview = new AutoLyrics.Option("current", state.shown().title(), state.shown().artist(),
                    state.shown().album(), state.shown().duration(), saved.text(), "").preview();
            lyricsPreview.setText(preview);
            lyricsPreview.setVisibility(View.VISIBLE);
            lyricsPreview.setOnClickListener(v -> previewSavedLyrics(state.shown().title(), saved));
        } else {
            lyricsPreview.setText("");
            lyricsPreview.setVisibility(View.GONE);
            lyricsPreview.setOnClickListener(null);
        }

        lyricsActions.removeAllViews();
        ui.gap(lyricsActions, 10);
        if (saved != null && saved.manual()) {
            Button clear = subtlePill("Clear manual lyrics", () -> retryLyricsLookup(target, state, true));
            lyricsActions.addView(ui.pills(clear));
        } else {
            Button retry = subtlePill("Retry lyrics lookup", () -> retryLyricsLookup(target, state, false));
            lyricsActions.addView(ui.pills(retry));
        }
        lyricsActions.setVisibility(View.VISIBLE);

        lyricsMatchesBox.removeAllViews();
        if (report != null && !report.candidates().isEmpty()) {
            TextView heading = ui.text("Suggested lyrics", 12, Ui.SOFT);
            heading.setPadding(ui.dp(2), 0, 0, ui.dp(6));
            lyricsMatchesBox.addView(heading);
            lyricsMatchesBox.addView(lyricsOptionList(target, state, report.candidates(), Ui.PANEL));
            lyricsMatchesBox.setVisibility(View.VISIBLE);
        } else {
            lyricsMatchesBox.setVisibility(View.GONE);
        }

        lyricsLogContainer.removeAllViews();
        if (report != null && (!report.log().isEmpty() || !report.reason().isEmpty())) {
            LinearLayout logContent = ui.block(12);
            logContent.setVisibility(View.GONE);
            logContent.addView(ui.text("Result: " + (report.reason().isEmpty() ? report.status() : report.reason()), 12, Ui.INK));
            if (!report.log().isEmpty()) {
                TextView lines = ui.text(TextUtils.join("\n", report.log()), 12, Ui.SOFT);
                lines.setPadding(0, ui.dp(6), 0, 0);
                logContent.addView(lines);
            }
            boolean[] open = {false};
            Button[] toggleRef = new Button[1];
            toggleRef[0] = subtlePill("Show lyrics log", () -> {
                open[0] = !open[0];
                toggleRef[0].setText(open[0] ? "Hide lyrics log" : "Show lyrics log");
                logContent.setVisibility(open[0] ? View.VISIBLE : View.GONE);
            });
            LinearLayout.LayoutParams toggleLp = new LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP);
            toggleLp.topMargin = ui.dp(8);
            lyricsLogContainer.addView(toggleRef[0], toggleLp);
            LinearLayout.LayoutParams contentLp = new LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP);
            contentLp.topMargin = ui.dp(6);
            lyricsLogContainer.addView(logContent, contentLp);
            lyricsLogContainer.setVisibility(View.VISIBLE);
        } else {
            lyricsLogContainer.setVisibility(View.GONE);
        }
    }

    private LinearLayout lyricsOptionList(Track target, TrackCredits.State state, List<AutoLyrics.Option> options, int background) {
        LinearLayout block = ui.block(0);
        block.setBackground(ui.shape(background, 14));
        for (int i = 0; i < options.size(); i++) {
            AutoLyrics.Option option = options.get(i);
            if (i > 0) {
                View rule = new View(app);
                rule.setBackgroundColor(0xff293735);
                LinearLayout.LayoutParams line = new LinearLayout.LayoutParams(Ui.MATCH, ui.dp(1));
                line.setMarginStart(ui.dp(14));
                line.setMarginEnd(ui.dp(14));
                block.addView(rule, line);
            }
            LinearLayout row = ui.row();
            row.setMinimumHeight(ui.dp(64));
            row.setPaddingRelative(ui.dp(14), ui.dp(10), ui.dp(8), ui.dp(10));
            row.setBackground(ui.press(Color.TRANSPARENT, 0));
            row.setFocusable(true);
            row.setOnClickListener(v -> previewLyricsOption(target, state, option));
            row.setAccessibilityDelegate(new View.AccessibilityDelegate() {
                @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(host, info);
                    info.setClassName(Button.class.getName());
                }
            });
            LinearLayout text = ui.col();
            TextView name = ui.text(option.trackName().isEmpty() ? state.shown().title() : option.trackName(), 15, Ui.INK);
            name.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            name.setMaxLines(2);
            name.setEllipsize(TextUtils.TruncateAt.END);
            text.addView(name);
            String sub = joinNonEmpty("  \u00b7  ", option.artistName(), option.albumName());
            if (!sub.isEmpty()) {
                TextView detail = ui.text(sub, 13, Ui.SOFT);
                detail.setMaxLines(2);
                detail.setEllipsize(TextUtils.TruncateAt.END);
                text.addView(detail);
            }
            String meta = lyricsOptionMeta(option);
            if (!meta.isEmpty()) {
                boolean exact = option.note().contains("Exact length") || option.note().contains("Embedded");
                TextView note = ui.text(meta, 12, exact ? Ui.MINT : Ui.SOFT);
                note.setPadding(0, ui.dp(2), 0, 0);
                text.addView(note);
            }
            String preview = option.preview();
            if (!preview.isEmpty()) {
                TextView snippet = ui.text(preview, 12, Ui.SOFT);
                snippet.setMaxLines(3);
                snippet.setEllipsize(TextUtils.TruncateAt.END);
                snippet.setLineSpacing(0, 1.2f);
                snippet.setPadding(0, ui.dp(6), 0, 0);
                text.addView(snippet);
            }
            ui.grow(row, text);
            row.addView(ui.marker(Glyph.Mark.FORWARD, 15, Ui.SOFT), ui.dp(28), ui.dp(28));
            block.addView(row, Ui.MATCH, Ui.WRAP);
        }
        return block;
    }

    private void previewSavedLyrics(String title, AutoLibrary.SavedLyrics saved) {
        if (closed || saved == null || saved.text() == null) return;
        if (activePreview != null && activePreview.isShowing()) activePreview.dismiss();
        Ui.Card preview = ui.card("SAVED LYRICS", title);
        String source = saved.manual()
                ? "Selected manually" + (saved.text().source().isEmpty() ? "" : "  \u00b7  " + saved.text().source())
                : saved.text().source();
        if (!source.isEmpty()) preview.body.addView(ui.text(source, 13, Ui.MINT));
        ui.gap(preview.body, 10);
        LinearLayout wordsBox = ui.block(14);
        TextView verse = ui.text(saved.text().body(), 14, Ui.INK);
        verse.setLineSpacing(0, 1.35f);
        wordsBox.addView(verse);
        preview.body.addView(wordsBox);
        preview.action("Close", false, null);
        activePreview = preview.dialog;
        preview.dialog.setOnDismissListener(d -> { if (activePreview == d) activePreview = null; });
        preview.show();
    }

    private void previewLyricsOption(Track target, TrackCredits.State state, AutoLyrics.Option option) {
        if (closed || option == null || option.text() == null) return;
        if (activePreview != null && activePreview.isShowing()) activePreview.dismiss();
        Ui.Card preview = ui.card("LYRICS PREVIEW", option.trackName().isEmpty() ? state.shown().title() : option.trackName());
        String sub = joinNonEmpty("  \u00b7  ", option.artistName(), option.albumName(),
                option.durationMs() > 0 ? Track.time(option.durationMs()) : "");
        if (!sub.isEmpty()) preview.body.addView(ui.text(sub, 13, Ui.SOFT));
        String meta = joinNonEmpty("  \u00b7  ", option.note(), option.text().source());
        if (!meta.isEmpty()) {
            TextView note = ui.text(meta, 12, Ui.MINT);
            note.setPadding(0, ui.dp(4), 0, 0);
            preview.body.addView(note);
        }
        ui.gap(preview.body, 10);
        LinearLayout wordsBox = ui.block(14);
        TextView verse = ui.text(option.text().body(), 14, Ui.INK);
        verse.setLineSpacing(0, 1.35f);
        wordsBox.addView(verse);
        preview.body.addView(wordsBox);
        preview.action("Cancel", false, null);
        preview.action("Use these lyrics", true, () -> applyManualLyrics(target, state, option));
        activePreview = preview.dialog;
        preview.dialog.setOnDismissListener(d -> { if (activePreview == d) activePreview = null; });
        preview.show();
    }

    private void applyManualLyrics(Track target, TrackCredits.State state, AutoLyrics.Option option) {
        if (closed || option == null || option.text() == null) return;
        String recordingId = state.shownInfo().recordingId();
        if (recordingId.isEmpty()) {
            app.message("Pick an artist & album match above first.");
            return;
        }
        lyricsStatus.setText("Saving lyrics...");
        lyricsStatus.setTextColor(Ui.SOFT);
        io.execute(() -> {
            try {
                autoLibrary.saveManualLyrics(state.raw(), state.rawInfo().source(), recordingId, state.shown(), option.text());
                app.runOnUiThread(() -> {
                    if (closed || app.isDestroyed()) return;
                    app.message("Saved lyrics");
                    loadLyrics(target, state);
                });
            } catch (IOException e) {
                app.runOnUiThread(() -> {
                    if (closed || app.isDestroyed()) return;
                    app.message(e.getMessage() == null ? "Couldn't save lyrics." : e.getMessage());
                    loadLyrics(target, state);
                });
            }
        });
    }

    private void retryLyricsLookup(Track target, TrackCredits.State state, boolean wasManual) {
        if (closed) return;
        String recordingId = state.shownInfo().recordingId();
        if (recordingId.isEmpty()) return;
        lyricsStatus.setText("Retrying lyrics lookup...");
        lyricsStatus.setTextColor(Ui.SOFT);
        lyricsPreview.setVisibility(View.GONE);
        io.execute(() -> {
            autoLibrary.retryLyrics(state.raw(), state.rawInfo().source(), recordingId, state.shown());
            app.runOnUiThread(() -> {
                if (closed || app.isDestroyed()) return;
                app.message(wasManual ? "Cleared manual lyrics; retrying lookup" : "Lyrics lookup queued");
                lyricsActions.removeAllViews();
                ui.gap(lyricsActions, 10);
                lyricsActions.addView(ui.pills(subtlePill("Retry lyrics lookup", () -> retryLyricsLookup(target, state, false))));
            });
        });
    }

    private void runLyricsSearch(Track target, TrackCredits.State state, EditText titleInput,
                                 EditText artistInput, EditText albumInput) {
        if (closed) return;
        String title = Library.clean(titleInput.getText().toString());
        String artist = Library.clean(artistInput.getText().toString());
        String album = Library.clean(albumInput.getText().toString());
        if (title.isEmpty()) {
            titleInput.setError("Enter a song title.");
            return;
        }
        titleInput.setError(null);
        if (lyricsSearchTask != null) lyricsSearchTask.cancel(true);
        lyricsSearchResults.removeAllViews();
        lyricsSearchStatus.setText("Searching LRCLIB...");
        long durationMs = state.recordingDuration() > 0 ? state.recordingDuration() : state.shown().duration();
        lyricsSearchTask = io.submit(() -> {
            try {
                List<AutoLyrics.Option> found = AutoLyrics.search(title, artist, album, durationMs);
                app.runOnUiThread(() -> {
                    if (closed || app.isDestroyed()) return;
                    lyricsSearchResults.removeAllViews();
                    if (found.isEmpty()) {
                        lyricsSearchStatus.setText("No usable lyrics found on LRCLIB. Try clearing the album or shortening the title.");
                    } else {
                        lyricsSearchStatus.setText(found.size() + (found.size() == 1 ? " result \u2014 tap to preview" : " results \u2014 tap to preview"));
                        LinearLayout list = lyricsOptionList(target, state, found, Ui.BG);
                        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP);
                        lp.topMargin = ui.dp(8);
                        lyricsSearchResults.addView(list, lp);
                    }
                });
            } catch (InterruptedException cancelled) {
                Thread.currentThread().interrupt();
            } catch (IOException e) {
                app.runOnUiThread(() -> {
                    if (closed || app.isDestroyed()) return;
                    String msg = Library.clean(e.getMessage());
                    lyricsSearchStatus.setText(msg.isEmpty() ? "LRCLIB search failed. Try again." : msg);
                });
            }
        });
    }

    private void loadReport(Track target, TrackCredits.State state) {
        io.execute(() -> {
            RecordingMatcher.Report report = autoLibrary.report(state.raw(), state.rawInfo());
            app.runOnUiThread(() -> {
                if (closed || app.isDestroyed()) return;
                renderReport(target, state, report);
            });
        });
    }

    private void renderReport(Track target, TrackCredits.State state, RecordingMatcher.Report report) {
        matchesBox.removeAllViews();
        logContainer.removeAllViews();
        if (!state.hasOverride() && !state.manualSkip()) {
            summaryStatus.setText(reportStatus(report));
        }
        if (report != null && !report.candidates().isEmpty()) {
            matchesBox.addView(candidateList(target, report.candidates(), Ui.PANEL));
        } else {
            String emptyText = report == null
                    ? "Automatic lookup hasn't run for this song yet."
                    : report.reason().isEmpty() ? "No suggested matches saved." : report.reason();
            matchesBox.addView(ui.text(emptyText, 13, Ui.SOFT));
            if (!state.hasOverride() && !searchOpen) setSearchOpen(true);
        }
        if (report != null) {
            LinearLayout logContent = ui.block(12);
            logContent.setVisibility(View.GONE);
            logContent.addView(ui.text("Result: " + (report.reason().isEmpty() ? report.status() : report.reason()), 12, Ui.INK));
            String queries = report.queries().isEmpty() ? "None" : TextUtils.join(", ", report.queries());
            TextView qView = ui.text("Queries: " + queries, 12, Ui.SOFT);
            qView.setPadding(0, ui.dp(4), 0, 0);
            logContent.addView(qView);
            if (!report.log().isEmpty()) {
                TextView lines = ui.text(TextUtils.join("\n", report.log()), 12, Ui.SOFT);
                lines.setPadding(0, ui.dp(6), 0, 0);
                logContent.addView(lines);
            }
            boolean[] open = {false};
            Button[] toggleRef = new Button[1];
            toggleRef[0] = subtlePill("Show lookup log", () -> {
                open[0] = !open[0];
                toggleRef[0].setText(open[0] ? "Hide lookup log" : "Show lookup log");
                logContent.setVisibility(open[0] ? View.VISIBLE : View.GONE);
            });
            LinearLayout.LayoutParams toggleLp = new LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP);
            toggleLp.topMargin = ui.dp(8);
            logContainer.addView(toggleRef[0], toggleLp);
            LinearLayout.LayoutParams contentLp = new LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP);
            contentLp.topMargin = ui.dp(6);
            logContainer.addView(logContent, contentLp);
            logContainer.setVisibility(View.VISIBLE);
        }
    }

    private LinearLayout candidateList(Track target, List<RecordingMatcher.Candidate> candidates, int background) {
        LinearLayout block = ui.block(0);
        block.setBackground(ui.shape(background, 14));
        for (int i = 0; i < candidates.size(); i++) {
            RecordingMatcher.Candidate candidate = candidates.get(i);
            if (i > 0) {
                View rule = new View(app);
                rule.setBackgroundColor(0xff293735);
                LinearLayout.LayoutParams line = new LinearLayout.LayoutParams(Ui.MATCH, ui.dp(1));
                line.setMarginStart(ui.dp(14));
                line.setMarginEnd(ui.dp(14));
                block.addView(rule, line);
            }
            LinearLayout row = ui.row();
            row.setMinimumHeight(ui.dp(60));
            row.setPaddingRelative(ui.dp(14), ui.dp(10), ui.dp(8), ui.dp(10));
            row.setBackground(ui.press(Color.TRANSPARENT, 0));
            row.setFocusable(true);
            row.setOnClickListener(v -> chooseCandidate(target, candidate));
            row.setAccessibilityDelegate(new View.AccessibilityDelegate() {
                @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(host, info);
                    info.setClassName(Button.class.getName());
                }
            });
            LinearLayout text = ui.col();
            TextView name = ui.text(candidate.title(), 15, Ui.INK);
            name.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            name.setMaxLines(2);
            name.setEllipsize(TextUtils.TruncateAt.END);
            text.addView(name);
            String album = candidate.displayAlbum();
            String sub = candidate.artist() + (album.isEmpty() ? "" : "  \u00b7  " + album);
            TextView detail = ui.text(sub, 13, Ui.SOFT);
            detail.setMaxLines(2);
            detail.setEllipsize(TextUtils.TruncateAt.END);
            text.addView(detail);
            String meta = candidateMeta(candidate);
            if (!meta.isEmpty()) {
                boolean confirmed = candidate.note().contains("Confirmed");
                TextView note = ui.text(meta, 12, confirmed ? Ui.MINT : Ui.SOFT);
                note.setPadding(0, ui.dp(2), 0, 0);
                text.addView(note);
            }
            ui.grow(row, text);
            row.addView(ui.marker(Glyph.Mark.FORWARD, 15, Ui.SOFT), ui.dp(28), ui.dp(28));
            block.addView(row, Ui.MATCH, Ui.WRAP);
        }
        return block;
    }

    private void chooseCandidate(Track target, RecordingMatcher.Candidate candidate) {
        if (busy || closed) return;
        setBusy(true, "Saving " + candidate.title() + "...");
        io.execute(() -> {
            try {
                RecordingMatcher.Match match = RecordingMatcher.resolve(candidate);
                credits.save(target, match);
                app.runOnUiThread(() -> {
                    if (closed || app.isDestroyed()) return;
                    app.refreshCredits();
                    app.message("Saved " + match.title());
                    card.dialog.dismiss();
                });
            } catch (InterruptedException cancelled) {
                Thread.currentThread().interrupt();
            } catch (IOException | IllegalArgumentException e) {
                app.runOnUiThread(() -> {
                    if (closed || app.isDestroyed()) return;
                    setBusy(false, "");
                    app.message(e.getMessage() == null ? "Couldn't save this match." : e.getMessage());
                });
            }
        });
    }

    private void runCatalogSearch(Track target, EditText queryInput) {
        if (busy || closed) return;
        String query = Library.clean(queryInput.getText().toString());
        if (query.isEmpty()) {
            queryInput.setError("Enter a song title or artist.");
            return;
        }
        queryInput.setError(null);
        if (searchTask != null) searchTask.cancel(true);
        searchResults.removeAllViews();
        searchStatus.setText("Searching Apple catalog...");
        searchTask = io.submit(() -> {
            try {
                List<RecordingMatcher.Candidate> found = RecordingMatcher.search(query);
                app.runOnUiThread(() -> {
                    if (closed || app.isDestroyed()) return;
                    searchResults.removeAllViews();
                    if (found.isEmpty()) {
                        searchStatus.setText("No matching songs found in Apple's catalog.");
                    } else {
                        searchStatus.setText(found.size() + (found.size() == 1 ? " result — tap to apply" : " results — tap to apply"));
                        LinearLayout list = candidateList(target, found, Ui.BG);
                        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP);
                        lp.topMargin = ui.dp(8);
                        searchResults.addView(list, lp);
                    }
                });
            } catch (InterruptedException cancelled) {
                Thread.currentThread().interrupt();
            } catch (IOException e) {
                app.runOnUiThread(() -> {
                    if (closed || app.isDestroyed()) return;
                    String msg = Library.clean(e.getMessage());
                    searchStatus.setText(msg.isEmpty() ? "Catalog search failed. Try again." : msg);
                });
            }
        });
    }

    private void saveManual(Track target, EditText titleInput, EditText artistInput, EditText albumInput) {
        if (busy || closed) return;
        String title = titleInput.getText().toString();
        String artist = artistInput.getText().toString();
        String album = albumInput.getText().toString();
        if (Library.clean(title).isEmpty() && Library.credit(artist).isEmpty() && Library.albumName(album).isEmpty()) {
            titleInput.setError("Enter a title, artist, or album.");
            return;
        }
        titleInput.setError(null);
        setBusy(true, "Saving song details...");
        io.execute(() -> {
            try {
                credits.saveManual(target, title, artist, album);
                app.runOnUiThread(() -> {
                    if (closed || app.isDestroyed()) return;
                    app.refreshCredits();
                    app.message("Saved song details");
                    card.dialog.dismiss();
                });
            } catch (IOException e) {
                app.runOnUiThread(() -> {
                    if (closed || app.isDestroyed()) return;
                    setBusy(false, "");
                    app.message(e.getMessage() == null ? "Couldn't save song details." : e.getMessage());
                });
            }
        });
    }

    private void useFileTags(Track target) {
        if (busy || closed) return;
        setBusy(true, "Restoring file tags...");
        io.execute(() -> {
            try {
                credits.clear(target);
                app.runOnUiThread(() -> {
                    if (closed || app.isDestroyed()) return;
                    app.refreshCredits();
                    app.message("Using file tags");
                    card.dialog.dismiss();
                });
            } catch (IOException e) {
                app.runOnUiThread(() -> {
                    if (closed || app.isDestroyed()) return;
                    setBusy(false, "");
                    app.message(e.getMessage() == null ? "Couldn't restore file tags." : e.getMessage());
                });
            }
        });
    }

    private void retryLookup(Track target, TrackCredits.State state) {
        if (busy || closed) return;
        setBusy(true, "Queueing automatic lookup...");
        io.execute(() -> {
            try {
                if (state.hasOverride() || state.manualSkip()) credits.resetToAutomatic(target);
                autoLibrary.retryRecording(state.rawInfo().source());
                app.runOnUiThread(() -> {
                    if (closed || app.isDestroyed()) return;
                    app.refreshCredits();
                    app.message("Automatic lookup queued");
                    card.dialog.dismiss();
                });
            } catch (IOException e) {
                app.runOnUiThread(() -> {
                    if (closed || app.isDestroyed()) return;
                    setBusy(false, "");
                    app.message(e.getMessage() == null ? "Couldn't restart automatic lookup." : e.getMessage());
                });
            }
        });
    }

    private void setBusy(boolean active, String note) {
        busy = active;
        actionNotice.setText(note);
        actionNotice.setVisibility(note.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void setSearchOpen(boolean open) {
        searchOpen = open;
        searchPanel.setVisibility(open ? View.VISIBLE : View.GONE);
        searchToggle.setText((open ? "\u25be  " : "\u25b8  ") + "Search Apple catalog");
    }

    private void setManualOpen(boolean open) {
        manualOpen = open;
        manualPanel.setVisibility(open ? View.VISIBLE : View.GONE);
        manualToggle.setText((open ? "\u25be  " : "\u25b8  ") + "Edit manually");
    }

    private void setLyricsSearchOpen(boolean open) {
        lyricsSearchOpen = open;
        lyricsSearchPanel.setVisibility(open ? View.VISIBLE : View.GONE);
        lyricsSearchToggle.setText((open ? "\u25be  " : "\u25b8  ") + "Search LRCLIB");
    }

    private Button sectionToggle(String label, boolean open, Runnable action) {
        Button b = ui.pill((open ? "\u25be  " : "\u25b8  ") + label, false, action);
        b.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        return b;
    }

    private Button subtlePill(String label, Runnable action) {
        Button b = ui.pill(label, false, action);
        b.setBackground(ui.press(Ui.BG, 14));
        return b;
    }

    private android.graphics.drawable.StateListDrawable inputBackground() {
        android.graphics.drawable.GradientDrawable focus = ui.shape(Ui.BG, 12);
        focus.setStroke(ui.dp(1), Ui.MINT);
        android.graphics.drawable.StateListDrawable states = new android.graphics.drawable.StateListDrawable();
        states.addState(new int[]{android.R.attr.state_focused}, focus);
        states.addState(new int[0], ui.shape(Ui.BG, 12));
        return states;
    }

    private static String initialStatus(TrackCredits.State state) {
        if (TrackCredits.ORIGIN_AUTOMATIC.equals(state.origin())) return "Matched automatically";
        if (TrackCredits.ORIGIN_MANUAL.equals(state.origin())) return "Selected manually";
        if (TrackCredits.ORIGIN_MANUAL_EDIT.equals(state.origin())) return "Edited manually";
        if (state.manualSkip()) return "Using file tags";
        return "Checking lookup status...";
    }

    private static String reportStatus(RecordingMatcher.Report report) {
        if (report == null) return "No match yet";
        int count = report.candidates().size();
        if (RecordingMatcher.STATUS_AMBIGUOUS.equals(report.status()) && count > 0)
            return "Ambiguous \u00b7 " + count + (count == 1 ? " candidate" : " candidates");
        if (RecordingMatcher.STATUS_ERROR.equals(report.status()))
            return "Lookup failed" + (report.reason().isEmpty() ? "" : " \u00b7 " + report.reason());
        if (!report.reason().isEmpty()) return report.reason();
        return "No match yet";
    }

    private static String candidateMeta(RecordingMatcher.Candidate c) {
        String time = c.durationMs() > 0 ? Track.time(c.durationMs()) : "";
        if (time.isEmpty()) return c.note();
        return c.note().isEmpty() ? time : time + "  \u00b7  " + c.note();
    }

    private static String lyricsStatusText(AutoLibrary.SavedLyrics saved, AutoLyrics.Report report) {
        if (saved != null && saved.text() != null) {
            String source = saved.text().source();
            if (saved.manual()) return source.isEmpty() ? "Selected manually" : "Selected manually  \u00b7  " + source;
            if (source.startsWith("Embedded")) return source;
            return source.isEmpty() ? "Lyrics saved" : "Saved from " + source;
        }
        if (report == null) return "Automatic lyrics lookup hasn't run yet";
        int count = report.candidates().size();
        if (AutoLyrics.STATUS_AMBIGUOUS.equals(report.status()) && count > 0)
            return "Ambiguous  \u00b7  " + count + (count == 1 ? " candidate" : " candidates");
        if (AutoLyrics.STATUS_ERROR.equals(report.status()))
            return "Lookup failed" + (report.reason().isEmpty() ? "" : "  \u00b7  " + report.reason());
        if (!report.reason().isEmpty()) return report.reason();
        return "Not found";
    }

    private static String lyricsOptionMeta(AutoLyrics.Option o) {
        String time = o.durationMs() > 0 ? Track.time(o.durationMs()) : "";
        return joinNonEmpty("  \u00b7  ", time, o.note());
    }

    private static String joinNonEmpty(String separator, String... parts) {
        StringBuilder out = new StringBuilder();
        for (String part : parts) {
            if (part == null || part.trim().isEmpty()) continue;
            if (out.length() > 0) out.append(separator);
            out.append(part.trim());
        }
        return out.toString();
    }
}
