package fm.akula.player;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.session.MediaController;
import androidx.media3.session.SessionToken;
import com.google.common.util.concurrent.ListenableFuture;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;

final class PlayerBar implements Player.Listener {
    final LinearLayout view;
    private final Activity ctx;
    private final Ui ui;
    private final TextView line, sub;
    private final Button miniPlay;
    private final Handler timer = new Handler(Looper.getMainLooper());
    private MediaController controller;
    private ListenableFuture<MediaController> pending;
    private AlertDialog dialog;
    private TextView title, artist, time;
    private Button toggle, shuffle, repeat, previous, next;
    private SeekBar seek;
    private boolean dragging;
    private String connectionStatus = "Connecting player...";

    PlayerBar(Activity ctx, Ui ui) {
        this.ctx = ctx;
        this.ui = ui;
        view = ui.row();
        view.setBackgroundColor(Ui.PANEL);
        ui.pad(view, 12, 4);
        LinearLayout names = ui.col();
        line = ui.text("Nothing playing", 17, Ui.INK);
        sub = ui.text("Select a track from your library", 13, Ui.SOFT);
        ui.singleLine(line);
        ui.singleLine(sub);
        names.addView(line);
        names.addView(sub);
        names.setContentDescription("Now playing");
        names.setFocusable(true);
        names.setOnClickListener(v -> open());
        ui.grow(view, names);
        miniPlay = ui.button("Play", this::togglePlayback);
        view.addView(miniPlay);
        miniPlay.setEnabled(false);
    }
    void connect() {
        SessionToken token = new SessionToken(ctx, new ComponentName(ctx, PlaybackService.class));
        ListenableFuture<MediaController> request = new MediaController.Builder(ctx, token).buildAsync();
        pending = request;
        request.addListener(() -> {
            if (pending != request) return;
            try {
                controller = request.get();
                controller.addListener(this);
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
    @Override public void onEvents(Player player, Player.Events events) { update(); }
    @Override public void onPlayerError(PlaybackException e) {
        message("Can't play this file: " + e.getErrorCodeName());
    }
    private void message(String text) { Toast.makeText(ctx, text, Toast.LENGTH_LONG).show(); }
    private void update() {
        boolean has = controller != null && controller.getCurrentMediaItem() != null;
        MediaMetadata m = has ? controller.getMediaMetadata() : null;
        String song = m == null || m.title == null ? "Nothing playing" : m.title.toString();
        String by = m == null || m.artist == null ? connectionStatus : m.artist.toString();
        String playText = has && controller.getPlayWhenReady() && controller.getPlaybackState() != Player.STATE_ENDED
                ? "Pause" : "Play";
        line.setText(song);
        sub.setText(by);
        miniPlay.setEnabled(has);
        miniPlay.setText(playText);
        if (dialog == null || !has) return;
        title.setText(song);
        artist.setText(by);
        toggle.setText(playText);
        previous.setEnabled(controller.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS));
        next.setEnabled(controller.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT));
        shuffle.setText(controller.getShuffleModeEnabled() ? "Shuffle on" : "Shuffle off");
        ui.active(shuffle, controller.getShuffleModeEnabled());
        int mode = controller.getRepeatMode();
        repeat.setText(mode == Player.REPEAT_MODE_ONE ? "Repeat one" : mode == Player.REPEAT_MODE_ALL ? "Repeat all" : "Repeat off");
        ui.active(repeat, mode != Player.REPEAT_MODE_OFF);
        tick.run();
    }
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            timer.removeCallbacks(this);
            if (dialog == null || controller == null) return;
            long duration = controller.getDuration(), position = controller.getCurrentPosition();
            seek.setEnabled(duration > 0 && controller.isCurrentMediaItemSeekable());
            if (!dragging) {
                seek.setProgress(duration > 0 ? (int)(position * 1000 / duration) : 0);
                time.setText(ctx.getString(R.string.playback_position, Track.time(position), duration > 0 ? Track.time(duration) : "--:--"));
            }
            timer.postDelayed(this, 550);
        }
    };
    private void open() {
        if (controller == null || controller.getCurrentMediaItem() == null) {
            message("Select a library track first."); return;
        }
        LinearLayout body = ui.col();
        ui.pad(body, 20, 12);
        title = ui.heading("");
        artist = ui.text("", 16, Ui.SOFT);
        time = ui.text("", 14, Ui.SOFT);
        seek = new SeekBar(ctx);
        seek.setContentDescription("Playback position");
        seek.setMax(1000);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onStartTrackingTouch(SeekBar s) { dragging = true; }
            public void onProgressChanged(SeekBar s, int value, boolean user) {
                if (user && controller != null && controller.getDuration() > 0)
                    time.setText(ctx.getString(R.string.playback_position, Track.time(controller.getDuration() * value / 1000), Track.time(controller.getDuration())));
            }
            public void onStopTrackingTouch(SeekBar s) {
                if (controller != null && controller.getDuration() > 0)
                    controller.seekTo(controller.getDuration() * s.getProgress() / 1000);
                dragging = false;
            }
        });
        body.addView(title);
        body.addView(artist);
        body.addView(seek);
        body.addView(time);
        LinearLayout transport = ui.row(), modes = ui.row();
        previous = ui.button("Previous", () -> controller.seekToPrevious());
        toggle = ui.button("Play", this::togglePlayback);
        next = ui.button("Next", () -> controller.seekToNext());
        shuffle = ui.button("Shuffle", () -> controller.setShuffleModeEnabled(!controller.getShuffleModeEnabled()));
        repeat = ui.button("Repeat", () -> controller.setRepeatMode(switch (controller.getRepeatMode()) {
            case Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL;
            case Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE;
            case Player.REPEAT_MODE_ONE -> Player.REPEAT_MODE_OFF;
            default -> throw new IllegalStateException("Unrecognized repeat mode");
        }));
        ui.grow(transport, previous);
        ui.grow(transport, toggle);
        ui.grow(transport, next);
        ui.grow(modes, shuffle);
        ui.grow(modes, repeat);
        body.addView(transport);
        body.addView(modes);
        dialog = new AlertDialog.Builder(ctx).setTitle("Now playing").setView(body)
                .setPositiveButton("Close", null).create();
        dialog.setOnDismissListener(d -> { dialog = null; dragging = false; timer.removeCallbacks(tick); });
        dialog.show();
        update();
    }
}
