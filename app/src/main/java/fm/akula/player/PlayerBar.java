package fm.akula.player;

import android.content.ComponentName;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import androidx.activity.ComponentDialog;
import androidx.core.graphics.Insets;
import androidx.core.view.AccessibilityDelegateCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import androidx.core.widget.NestedScrollView;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.session.MediaController;
import androidx.media3.session.SessionToken;
import com.google.common.util.concurrent.ListenableFuture;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;

final class PlayerBar implements Player.Listener {
    final LinearLayout view;
    private final MainActivity ctx;
    private final Ui ui;
    private final LinearLayout summary;
    private final TextView line, sub, miniSleep;
    private final Moon miniMoon;
    private final ImageButton miniPlay;
    private final ImageView miniArt;
    final Artwork artwork;
    private final Handler timer = new Handler(Looper.getMainLooper());
    private final Runnable minute = this::showSleep;
    private MediaController controller;
    private ListenableFuture<MediaController> pending;
    private ComponentDialog dialog;
    private SleepPanel sleep;
    private TextView title, artist, time, length;
    private ImageView largeArt;
    private CoverPanel cover;
    private int coverWidth;
    private ImageButton toggle, shuffle, repeat, previous, next, details;
    private SeekBar seek;
    private Consumer<Track> onDetails;
    private boolean dragging;
    private String connectionStatus = "Connecting player...";

    PlayerBar(MainActivity ctx, Ui ui) {
        this.ctx = ctx;
        this.ui = ui;
        boolean compact = ui.shortLandscape();
        view = ui.row();
        view.setBackground(ui.shape(Ui.PANEL, 16));
        ui.pad(view, compact ? 3 : 6, compact ? 0 : 4);
        summary = ui.row();
        summary.setMinimumHeight(ui.dp(48));
        summary.setBackground(ui.press(Color.TRANSPARENT, 12));
        miniArt = ui.cover(9);
        int sleeve = ui.dp(compact ? 36 : 44);
        summary.addView(miniArt, sleeve, sleeve);
        if (compact && (ui.largeType() || ctx.getResources().getConfiguration().screenWidthDp < 600))
            miniArt.setVisibility(View.GONE);
        LinearLayout names = ui.col();
        ui.pad(names, compact ? 6 : 10, 0);
        line = ui.text("Nothing playing", 16, Ui.INK);
        line.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        sub = ui.text(connectionStatus, 13, Ui.SOFT);
        ui.singleLine(line);
        ui.singleLine(sub);
        miniMoon = new Moon(ui.dp(14), Ui.MINT);
        miniSleep = ui.text("", 13, Ui.MINT);
        miniSleep.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        miniSleep.setFontFeatureSettings("tnum");
        miniSleep.setCompoundDrawablesRelativeWithIntrinsicBounds(miniMoon, null, null, null);
        miniSleep.setCompoundDrawablePadding(ui.dp(2));
        miniSleep.setPaddingRelative(ui.dp(8), 0, 0, 0);
        miniSleep.setVisibility(View.GONE);
        LinearLayout second = ui.row();
        ui.grow(second, sub);
        second.addView(miniSleep);
        second.addOnLayoutChangeListener((v, l, t, r, b, oldL, oldT, oldR, oldB) -> { if (r - l != oldR - oldL) v.post(minute); });
        names.addView(line);
        names.addView(second);
        names.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        ui.grow(summary, names);
        summary.setContentDescription("Now playing");
        summary.setScreenReaderFocusable(true);
        ViewCompat.setAccessibilityDelegate(summary, new AccessibilityDelegateCompat() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfoCompat info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName(Button.class.getName());
                if (SleepTimer.LIVE.on()) info.setStateDescription(ViewCompat.getStateDescription(host) + ", sleep timer, "
                        + SleepPanel.spell(SleepTimer.LIVE.minutes()) + " left");
            }
        });
        summary.setOnClickListener(v -> open());
        summary.setEnabled(false);
        ui.grow(view, summary);
        miniPlay = ui.icon(Glyph.Mark.PLAY, "Play", 22, Ui.INK, Color.TRANSPARENT, this::togglePlayback);
        view.addView(miniPlay, ui.dp(48), ui.dp(48));
        miniPlay.setEnabled(false);
        Ui.readAfter(miniPlay, summary);
        artwork = new Artwork(ctx, this::showArt);
    }
    void beforeNavigation(View firstTab) { Ui.readAfter(firstTab, miniPlay); }
    void onDetails(Consumer<Track> handler) {
        onDetails = handler;
        if (dialog != null) update();
    }
    private void openDetails() {
        Consumer<Track> handler = onDetails;
        MediaItem current = controller == null ? null : controller.getCurrentMediaItem();
        Track resolved = current == null ? null : ctx.trackFor(current.mediaId);
        if (handler != null && resolved != null) handler.accept(resolved);
    }
    private void showArt(Bitmap image) {
        if (image == null) miniArt.setImageDrawable(new CoverTile()); else miniArt.setImageBitmap(image);
        if (largeArt == null) return;
        int height = image == null ? coverWidth : Math.min(coverWidth,
                Math.max(coverWidth * 9 / 16, Math.round(coverWidth * ((float) image.getHeight() / image.getWidth()))));
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) largeArt.getLayoutParams();
        if (lp.height != height) { lp.height = height; largeArt.setLayoutParams(lp); }
        if (image == null) largeArt.setImageDrawable(new CoverTile()); else largeArt.setImageBitmap(image);
    }
    void connect() {
        connectionStatus = "Connecting player...";
        SleepTimer.LIVE.watch(minute);
        SessionToken token = new SessionToken(ctx, new ComponentName(ctx, PlaybackService.class));
        ListenableFuture<MediaController> request = new MediaController.Builder(ctx, token)
                .setListener(new MediaController.Listener() {
                    @Override public void onDisconnected(MediaController lost) {
                        if (controller == lost && cover != null) cover.bind(null, null);
                    }
                }).buildAsync();
        pending = request;
        request.addListener(() -> {
            if (pending != request) return;
            try {
                controller = request.get();
                controller.addListener(this);
                if (controller.getPlayWhenReady()) ctx.stopPreview();
                connectionStatus = "Select a track from your library";
            } catch (ExecutionException e) {
                connectionStatus = "Player unavailable: " + e.getCause().getMessage();
                message(connectionStatus);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                connectionStatus = "Player connection interrupted.";
                message(connectionStatus);
            }
            update();
        }, ctx.getMainExecutor());
    }
    void disconnect() {
        if (dialog != null) dialog.dismiss();
        SleepTimer.LIVE.watch(() -> {});
        timer.removeCallbacks(minute);
        summary.setEnabled(false);
        miniPlay.setEnabled(false);
        if (controller != null) controller.removeListener(this);
        controller = null;
        ListenableFuture<MediaController> request = pending;
        pending = null;
        if (request != null) MediaController.releaseFuture(request);
    }
    void play(List<Track> tracks, Track start) {
        if (controller == null) { message(connectionStatus); return; }
        int index = tracks.indexOf(start);
        if (index < 0) { message("That track is no longer in this list."); return; }
        List<MediaItem> items = new ArrayList<>(tracks.size());
        for (Track track : tracks) items.add(track.item());
        controller.setMediaItems(items, index, 0);
        controller.prepare();
        controller.play();
    }
    /** Media IDs in the play queue, or null while the player isn't connected. */
    Set<String> queued() {
        if (controller == null || !controller.isConnected()) return null;
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < controller.getMediaItemCount(); i++) ids.add(controller.getMediaItemAt(i).mediaId);
        return ids;
    }
    void remove(String mediaId) {
        if (controller == null || !controller.isConnected()) return;
        for (int i = controller.getMediaItemCount() - 1; i >= 0; i--)
            if (mediaId.equals(controller.getMediaItemAt(i).mediaId)) controller.removeMediaItem(i);
    }
    private void togglePlayback() {
        if (controller == null || controller.getCurrentMediaItem() == null) return;
        if (controller.getPlayWhenReady() && controller.getPlaybackState() != Player.STATE_ENDED) {
            controller.pause();
        } else {
            if (controller.getPlaybackState() == Player.STATE_ENDED) controller.seekToDefaultPosition();
            if (controller.getPlaybackState() == Player.STATE_IDLE) controller.prepare();
            controller.play();
        }
    }
    void pauseForPreview() {
        if (controller != null && controller.getPlayWhenReady()) controller.pause();
    }
    @Override public void onPlayWhenReadyChanged(boolean playWhenReady, int reason) {
        if (playWhenReady) ctx.stopPreview();
    }
    @Override public void onEvents(Player player, Player.Events events) {
        // The sleep timer moves the volume four times a second in its last minute. Nothing here shows that.
        if (events.size() > 1 || !events.contains(Player.EVENT_VOLUME_CHANGED)) update();
    }
    @Override public void onPlayerError(PlaybackException e) {
        message("Can't play this file: " + e.getErrorCodeName());
    }
    private void message(String text) { Toast.makeText(ctx, text, Toast.LENGTH_LONG).show(); }
    private static String label(CharSequence live, CharSequence queued, String missing) {
        return live != null && live.length() != 0 ? live.toString()
                : queued != null && queued.length() != 0 ? queued.toString() : missing;
    }
    void refreshMetadata() { if (controller != null) update(); }
    void refreshLyrics() {
        if (cover == null) return;
        MediaItem current = controller == null || !controller.isConnected() ? null : controller.getCurrentMediaItem();
        String id = current == null ? null : current.mediaId;
        cover.bind(id, TextUtils.isEmpty(id) || controller.getPlaybackState() == Player.STATE_IDLE
                ? null : ctx.lyricsFor(id));
    }
    private void update() {
        MediaItem current = controller == null ? null : controller.getCurrentMediaItem();
        boolean has = current != null;
        MediaMetadata m = has ? controller.getMediaMetadata() : MediaMetadata.EMPTY;
        MediaMetadata queued = has ? current.mediaMetadata : MediaMetadata.EMPTY;
        Track resolved = has ? ctx.trackFor(current.mediaId) : null;
        String song = resolved != null ? resolved.title() : label(m.title, queued.title, has ? "Untitled" : "Nothing playing");
        String by = resolved != null ? resolved.artist() : label(m.artist, queued.artist, has ? "Unknown artist" : connectionStatus);
        String playText = has && controller.getPlayWhenReady() && controller.getPlaybackState() != Player.STATE_ENDED
                ? "Pause" : "Play";
        Ui.updateText(line, song);
        Ui.updateText(sub, by);
        String state = !has ? by : controller.getPlaybackState() == Player.STATE_BUFFERING ? "Buffering"
                : controller.getPlaybackState() == Player.STATE_ENDED ? "Finished" : controller.isPlaying() ? "Playing" : "Paused";
        String description = has ? song + ", " + by + ", " + state : song + ". " + state;
        if (!TextUtils.equals(description, ViewCompat.getStateDescription(summary)))
            ViewCompat.setStateDescription(summary, description);
        summary.setEnabled(has);
        artwork.select(resolved != null ? resolved.uri().toString() : has ? current.mediaId : "");
        Glyph.Mark playMark = playText.equals("Pause") ? Glyph.Mark.PAUSE : Glyph.Mark.PLAY;
        ui.iconState(miniPlay, playMark, playText, Ui.INK, has);
        showSleep();
        if (dialog == null) return;
        refreshLyrics();
        if (!has) { dialog.dismiss(); return; }
        boolean canInspect = resolved != null && onDetails != null;
        details.setVisibility(canInspect ? View.VISIBLE : View.GONE);
        details.setEnabled(canInspect);
        Ui.updateText(title, song);
        String album = resolved != null ? resolved.album() : label(m.albumTitle, queued.albumTitle, "");
        if (!album.isEmpty() && !"Unknown album".equals(album) && !"Folder audio".equals(album)) {
            SpannableStringBuilder credit = new SpannableStringBuilder(by);
            int split = credit.length(); credit.append("  \u00b7  ").append(album);
            credit.setSpan(new ForegroundColorSpan(Ui.SOFT), split, credit.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            Ui.updateText(artist, credit);
        } else Ui.updateText(artist, by);
        ui.iconState(toggle, playMark, playText, Ui.BG, true);
        ui.iconState(previous, Glyph.Mark.PREVIOUS, "Previous track", Ui.INK, controller.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS));
        ui.iconState(next, Glyph.Mark.NEXT, "Next track", Ui.INK, controller.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT));
        boolean mixed = controller.getShuffleModeEnabled();
        ui.iconState(shuffle, Glyph.Mark.SHUFFLE, mixed ? "Shuffle on" : "Shuffle off", mixed ? Ui.MINT : Ui.SOFT, true);
        shuffle.setSelected(mixed);
        int mode = controller.getRepeatMode();
        ui.iconState(repeat, mode == Player.REPEAT_MODE_ONE ? Glyph.Mark.REPEAT_ONE : Glyph.Mark.REPEAT,
                mode == Player.REPEAT_MODE_ONE ? "Repeat one" : mode == Player.REPEAT_MODE_ALL ? "Repeat all" : "Repeat off",
                mode == Player.REPEAT_MODE_OFF ? Ui.SOFT : Ui.MINT, true);
        repeat.setSelected(mode != Player.REPEAT_MODE_OFF);
        tick.run();
    }
    /** Shows the sleep timer's minutes. While music plays, one call at the phone's next full minute keeps them right. */
    private void showSleep() {
        timer.removeCallbacks(minute);
        boolean on = controller != null && SleepTimer.LIVE.on();
        if (on) {
            Ui.updateText(miniSleep, SleepPanel.brief(SleepTimer.LIVE.minutes()));
            miniMoon.set(true, SleepTimer.LIVE.spent());
        }
        float room = ((View) miniSleep.getParent()).getWidth(), width = miniSleep.getCompoundPaddingStart()
                + miniSleep.getPaint().measureText(miniSleep.getText().toString());
        // In a narrow mini-player the artist matters more.
        miniSleep.setVisibility(on && (room == 0 || width <= room / 2) ? View.VISIBLE : View.GONE);
        if (sleep != null) sleep.refresh();
        if (on && !SleepTimer.LIVE.waiting())
            timer.postDelayed(minute, SleepTimer.MINUTE - System.currentTimeMillis() % SleepTimer.MINUTE);
    }
    private String titleOf(MediaItem item) {
        Track track = ctx.trackFor(item.mediaId);
        return track != null ? track.title() : label(null, item.mediaMetadata.title, "Untitled");
    }
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            timer.removeCallbacks(this);
            if (dialog == null || controller == null) return;
            long duration = controller.getDuration(), position = controller.getCurrentPosition();
            seek.setEnabled(duration > 0 && controller.isCurrentMediaItemSeekable());
            if (!dragging) {
                int progress = duration > 0 ? (int) (position * 1000 / duration) : 0;
                if (seek.getProgress() != progress) seek.setProgress(progress);
                Ui.updateText(time, Track.time(position));
                Ui.updateText(length, duration > 0 ? Track.time(duration) : "--:--");
            }
            if (controller.isPlaying()) timer.postDelayed(this, 550);
        }
    };
    private void open() {
        if (controller == null || controller.getCurrentMediaItem() == null) {
            message("Select a library track first."); return;
        }
        if (dialog != null) return;
        WindowInsetsCompat insets = ViewCompat.getRootWindowInsets(view);
        Insets bars = insets == null ? Insets.NONE : insets.getInsets(
                WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
        int safeWidth = view.getRootView().getWidth() - bars.left - bars.right;
        int safeHeight = view.getRootView().getHeight() - bars.top - bars.bottom;
        boolean compact = ui.shortLandscape();
        int width = Math.max(1, Math.min(ui.dp(compact ? 660 : 500), safeWidth - ui.dp(16)));
        int padding = compact || width < ui.dp(320) ? 12 : 20;
        int inside = Math.max(1, width - 2 * ui.dp(padding));
        dialog = new ComponentDialog(ctx);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setTitle("Now playing");
        LinearLayout sheet = ui.col();
        GradientDrawable surface = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xff253c38, Ui.BG});
        surface.setCornerRadius(ui.dp(24));
        sheet.setBackground(surface);
        sheet.setClipToOutline(true);
        LinearLayout header = ui.row();
        ui.pad(header, padding, compact ? 0 : 4);
        TextView heading = ui.eyebrow("NOW PLAYING");
        heading.setAccessibilityHeading(true);
        ui.grow(header, heading);
        sleep = new SleepPanel(ui, dialog, heading, this::titleOf);
        Ui.readAfter(sleep.crescent, heading);
        details = ui.icon(Glyph.Mark.MORE, "Song details", 20, Ui.SOFT, Color.TRANSPARENT, this::openDetails);
        details.setVisibility(View.GONE);
        details.setEnabled(false);
        Ui.readAfter(details, sleep.crescent);
        ImageButton close = ui.icon(Glyph.Mark.DOWN, "Close now playing", 23, Ui.INK, Color.TRANSPARENT, dialog::dismiss);
        header.addView(sleep.icons(details, close)); sheet.addView(header);
        NestedScrollView scroll = new NestedScrollView(ctx);
        LinearLayout body = ui.col();
        ui.pad(body, padding, compact ? 6 : 12);
        boolean beside = compact && inside >= ui.dp(320);
        coverWidth = Math.max(1, Math.min(Math.min(beside ? inside / 4 : inside,
                ui.dp(compact ? 128 : ui.largeType() ? 200 : 300)), safeHeight / (ui.largeType() ? 4 : 3)));
        largeArt = ui.cover(18);
        LinearLayout.LayoutParams coverSizeParams = new LinearLayout.LayoutParams(coverWidth, coverWidth);
        largeArt.setElevation(ui.dp(3));
        sleep.cover(largeArt);
        boolean wide = beside && !ui.largeType() && inside >= ui.dp(460);
        int modeWidth = Math.min(inside, ui.dp(wide ? 184 : ui.largeType() ? 320 : 220));
        sleep.room(inside - (wide ? modeWidth : 0));
        cover = new CoverPanel(ui, largeArt, modeWidth, this::refreshLyrics);
        Ui.readAfter(cover.artMode, close);
        LinearLayout.LayoutParams modesSize = new LinearLayout.LayoutParams(modeWidth, Ui.WRAP);
        if (wide) {
            header.addView(cover.modes, 1, modesSize);
        } else {
            modesSize.gravity = Gravity.CENTER_HORIZONTAL;
            modesSize.bottomMargin = ui.dp(8);
            body.addView(cover.modes, modesSize);
        }
        int readerHeight = Math.max(coverWidth, cover.verse.getLineHeight() * 3 + ui.dp(24));
        LinearLayout.LayoutParams readerSize = new LinearLayout.LayoutParams(
                wide ? (inside - ui.dp(16)) * 3 / 5 : Ui.MATCH, readerHeight);
        LinearLayout credits = ui.col();
        title = ui.text("", compact ? 22 : 27, Ui.INK);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        title.setAccessibilityHeading(true);
        artist = ui.text("", 17, Ui.MINT);
        credits.addView(title);
        credits.addView(artist);
        View words = sleep.words(credits);
        if (beside) {
            LinearLayout lead = ui.row();
            coverSizeParams.setMarginEnd(ui.dp(16));
            lead.addView(largeArt, coverSizeParams);
            if (wide) {
                readerSize.setMarginEnd(ui.dp(16));
                lead.addView(cover.reader, readerSize);
            } else {
                readerSize.bottomMargin = ui.dp(8);
                body.addView(cover.reader, readerSize);
            }
            ui.grow(lead, words);
            body.addView(lead);
        } else {
            coverSizeParams.gravity = Gravity.CENTER_HORIZONTAL;
            body.addView(largeArt, coverSizeParams);
            body.addView(cover.reader, readerSize);
            ui.gap(body, ui.largeType() || compact ? 8 : 16);
            body.addView(words);
        }
        showArt(artwork.current());
        time = ui.text("", 13, Ui.SOFT);
        length = ui.text("", 13, Ui.SOFT); length.setGravity(Gravity.END);
        time.setFontFeatureSettings("tnum"); length.setFontFeatureSettings("tnum");
        time.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        length.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        seek = new SeekBar(ctx);
        seek.setContentDescription("Playback position");
        ViewCompat.setAccessibilityDelegate(seek, new AccessibilityDelegateCompat() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfoCompat info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setStateDescription(controller != null && controller.getDuration() > 0
                        ? time.getText() + " of " + length.getText() : time.getText() + ", duration unavailable");
            }
        });
        seek.setMax(1000);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onStartTrackingTouch(SeekBar s) { dragging = true; }
            public void onProgressChanged(SeekBar s, int value, boolean user) {
                if (user && controller != null && controller.getDuration() > 0) {
                    long target = controller.getDuration() * value / 1000;
                    Ui.updateText(time, Track.time(target));
                    if (!dragging) controller.seekTo(target); // Keyboard and accessibility actions have no touch-up.
                }
            }
            public void onStopTrackingTouch(SeekBar s) {
                if (controller != null && controller.getDuration() > 0)
                    controller.seekTo(controller.getDuration() * s.getProgress() / 1000);
                dragging = false;
            }
        });
        ui.gap(body, compact ? 0 : 6);
        seek.setPadding(ui.dp(12), 0, ui.dp(12), 0);
        LinearLayout bar = ui.col();
        ui.pad(bar, padding, 0);
        bar.addView(seek, Ui.MATCH, ui.dp(48));
        LinearLayout times = ui.row();
        ui.grow(times, time); ui.grow(times, length); bar.addView(times);
        ui.gap(bar, compact ? 4 : 10);
        // The sleep timer's wave reaches the sheet's edges and the top of the play button, and its moon glows past them.
        LinearLayout.LayoutParams full = new LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP);
        full.setMarginStart(-ui.dp(padding)); full.setMarginEnd(-ui.dp(padding));
        body.setClipToPadding(false); body.setClipChildren(false);
        body.addView(sleep.wave(bar, time, ui.dp(padding)), full);
        addTransport(body, inside, compact);
        ui.gap(body, compact ? 4 : 12);
        scroll.addView(body); sheet.addView(scroll); dialog.setContentView(sheet);
        Window window = dialog.getWindow();
        WindowCompat.setDecorFitsSystemWindows(window, true);
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        window.setDimAmount(.65f);
        dialog.setOnDismissListener(d -> {
            timer.removeCallbacks(tick);
            sleep.close();
            dialog = null; sleep = null; largeArt = null; cover = null; dragging = false;
            title = artist = time = length = null;
            toggle = shuffle = repeat = previous = next = details = null;
            seek = null;
        });
        dialog.show();
        window.setLayout(width, WindowManager.LayoutParams.WRAP_CONTENT);
        update();
    }
    static final class CoverPanel {
        final LinearLayout modes;
        final NestedScrollView reader;
        final TextView verse, source;
        final Button artMode, lyricsMode;
        private final ImageView art;
        private String mediaId;
        private AutoLyrics.Text entry;

        CoverPanel(Ui ui, ImageView art, int modeWidth, Runnable refresh) {
            this.art = art;
            modes = ui.row();
            modes.setBackground(ui.shape(Ui.PANEL, 14));
            ui.pad(modes, 3, 3);
            artMode = ui.segment("Artwork", () -> select(false));
            lyricsMode = ui.segment("Lyrics", () -> {
                // A tap on the outgoing track must not open the incoming track's lyrics.
                String before = mediaId;
                refresh.run();
                if (entry != null && Objects.equals(before, mediaId)) select(true);
            });
            Ui.readAfter(lyricsMode, artMode);
            int free = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
            artMode.measure(free, free);
            lyricsMode.measure(free, free);
            int minimum = 2 * Math.max(artMode.getMeasuredWidth(), lyricsMode.getMeasuredWidth());
            if (modeWidth - modes.getPaddingLeft() - modes.getPaddingRight() < minimum) {
                modes.setOrientation(LinearLayout.VERTICAL);
                modes.addView(artMode, Ui.MATCH, Ui.WRAP);
                modes.addView(lyricsMode, Ui.MATCH, Ui.WRAP);
            } else {
                ui.grow(modes, artMode);
                ui.grow(modes, lyricsMode);
            }
            modes.setVisibility(View.GONE);
            reader = new NestedScrollView(ui.ctx);
            reader.setBackground(ui.shape(Ui.PANEL, 18));
            reader.setClipToOutline(true);
            reader.setAccessibilityPaneTitle("Lyrics");
            LinearLayout lines = ui.col();
            ui.pad(lines, 14, 12);
            verse = ui.text("", 17, Ui.INK);
            verse.setLineSpacing(ui.dp(3), 1f);
            Ui.readAfter(verse, lyricsMode);
            lines.addView(verse);
            ui.gap(lines, 8);
            source = ui.text("", 13, Ui.SOFT);
            lines.addView(source);
            Ui.readAfter(source, verse);
            reader.addView(lines, Ui.MATCH, Ui.WRAP);
            select(false);
        }

        void bind(String id, AutoLyrics.Text next) {
            if (TextUtils.isEmpty(id) || next != null && (TextUtils.isEmpty(next.body())
                    || TextUtils.getTrimmedLength(next.body()) == 0)) next = null;
            boolean changedTrack = !Objects.equals(mediaId, id);
            if (!changedTrack && Objects.equals(entry, next)) return;
            mediaId = id;
            entry = next;
            if (changedTrack || next == null) {
                select(false);
                reader.scrollTo(0, 0);
            }
            Ui.updateText(verse, next == null ? "" : next.body());
            Ui.updateText(source, next == null ? "" : next.source());
            modes.setVisibility(next == null ? View.GONE : View.VISIBLE);
        }

        private void select(boolean lyrics) {
            artMode.setSelected(!lyrics);
            lyricsMode.setSelected(lyrics);
            art.setVisibility(lyrics ? View.GONE : View.VISIBLE);
            reader.setVisibility(lyrics ? View.VISIBLE : View.GONE);
        }
    }
    private void addTransport(LinearLayout body, int inside, boolean compact) {
        previous = ui.icon(Glyph.Mark.PREVIOUS, "Previous track", 27, Ui.INK, Color.TRANSPARENT, () -> controller.seekToPrevious());
        toggle = ui.icon(Glyph.Mark.PLAY, "Play", 29, Ui.BG, Ui.MINT, this::togglePlayback);
        next = ui.icon(Glyph.Mark.NEXT, "Next track", 27, Ui.INK, Color.TRANSPARENT, () -> controller.seekToNext());
        shuffle = ui.icon(Glyph.Mark.SHUFFLE, "Shuffle off", 22, Ui.SOFT, Color.TRANSPARENT,
                () -> controller.setShuffleModeEnabled(!controller.getShuffleModeEnabled()));
        repeat = ui.icon(Glyph.Mark.REPEAT, "Repeat off", 22, Ui.SOFT, Color.TRANSPARENT, () -> controller.setRepeatMode(switch (controller.getRepeatMode()) {
            case Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL;
            case Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE;
            case Player.REPEAT_MODE_ONE -> Player.REPEAT_MODE_OFF;
            default -> throw new IllegalStateException("Unrecognized repeat mode");
        }));
        int primary = ui.dp(compact ? 52 : 64), target = ui.dp(48);
        boolean split = inside < primary + 4 * target;
        LinearLayout transport = ui.row();
        ImageButton[] buttons = split ? new ImageButton[]{previous, toggle, next}
                : new ImageButton[]{shuffle, previous, toggle, next, repeat};
        for (ImageButton b : buttons) {
            if (b == toggle) transport.addView(b, primary, primary);
            else transport.addView(b, new LinearLayout.LayoutParams(0, target, 1));
        }
        body.addView(transport);
        if (split) {
            LinearLayout modes = ui.row();
            ui.grow(modes, shuffle); ui.grow(modes, repeat);
            body.addView(modes);
        }
    }
}
