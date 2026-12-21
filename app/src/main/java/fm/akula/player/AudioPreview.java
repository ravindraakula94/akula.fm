package fm.akula.player;

import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.MessageQueue;
import android.os.SystemClock;
import androidx.annotation.OptIn;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.ExoPlayer;
import fm.akula.player.DiscoverDiagnostics.Event;
import java.util.HashMap;
import java.util.Map;

/** Each open tile keeps its own playhead, but only the selected tile owns a player. */
final class AudioPreview implements Player.Listener {
    record State(boolean loading, boolean playing, long position, long duration) {}

    private static final class Tile {
        final String id;
        Uri audio;
        long position, duration;

        Tile(YouTube.Video video) {
            id = video.id();
            if (!video.length().isEmpty()) {
                for (String part : video.length().split(":")) duration = duration * 60 + Long.parseLong(part);
                duration *= 1000;
            }
        }
    }

    private final MainActivity ctx;
    private final DownloadQueue downloads;
    private final Runnable layout, refresh;
    private final Map<String, Tile> tiles = new HashMap<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable tick = this::update;
    private Tile selected;
    private ExoPlayer player, idlePlayer;
    private final MessageQueue.IdleHandler warmPlayer = () -> {
        if (selected != null && selected.audio == null && idlePlayer == null) idlePlayer = createPlayer();
        return false;
    };

    AudioPreview(MainActivity ctx, DownloadQueue downloads, Runnable layout, Runnable refresh) {
        this.ctx = ctx;
        this.downloads = downloads;
        this.layout = layout;
        this.refresh = refresh;
    }

    State state(String id) {
        Tile tile = tiles.get(id);
        if (tile == null) return null;
        if (tile != selected || player == null)
            return new State(tile.audio == null, false, tile.position, tile.duration);
        boolean loading = player.getPlaybackState() != Player.STATE_READY;
        return new State(loading, player.getPlayWhenReady(), player.getCurrentPosition(), tile.duration);
    }

    void toggle(YouTube.Video video) {
        Tile tile = tiles.get(video.id());
        if (tile == null) {
            long tapped = SystemClock.elapsedRealtime();
            release();
            Tile opened = new Tile(video);
            tiles.put(opened.id, opened);
            selected = opened;
            layout.run();
            downloads.preview(video, tapped, uri -> {
                if (tiles.get(opened.id) != opened) return;
                if (uri == null) { dismiss(opened.id); return; }
                opened.audio = uri;
                if (selected == opened) play(opened);
                else refresh.run();
            });
            // Let the loading tile draw first, then overlap construction with the wait for audio.
            if (selected == opened && opened.audio == null) Looper.myQueue().addIdleHandler(warmPlayer);
        } else if (tile.audio != null) {
            if (tile != selected) {
                release();
                play(tile);
            } else if (player.getPlayWhenReady()) player.pause();
            else {
                ctx.player.pauseForPreview();
                player.play();
            }
        }
    }

    @OptIn(markerClass = UnstableApi.class)
    private ExoPlayer createPlayer() {
        // Start with the first playable samples, but keep Media3's recovery buffer after a stall.
        DefaultLoadControl loadControl = new DefaultLoadControl.Builder()
                .setBufferDurationsMsForLocalPlayback(
                        DefaultLoadControl.DEFAULT_MIN_BUFFER_FOR_LOCAL_PLAYBACK_MS,
                        DefaultLoadControl.DEFAULT_MAX_BUFFER_FOR_LOCAL_PLAYBACK_MS, 0,
                        DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_FOR_LOCAL_PLAYBACK_MS)
                .build();
        return new ExoPlayer.Builder(ctx)
                .setMediaSourceFactory(PlaybackFiles.LIVE.sources(ctx))
                .setLoadControl(loadControl)
                .build();
    }

    @OptIn(markerClass = UnstableApi.class)
    private void play(Tile tile) {
        selected = tile;
        downloads.playback(tile.id, Event.PLAYER_PREPARING);
        ctx.player.pauseForPreview();
        player = idlePlayer != null ? idlePlayer : createPlayer();
        idlePlayer = null;
        player.setAudioAttributes(AudioAttributes.DEFAULT, true);
        player.setHandleAudioBecomingNoisy(true);
        player.addListener(this);
        PlaybackFiles.LIVE.preview(tile.audio);
        downloads.setPreviewSource(player, tile.audio, tile.position);
        player.prepare();
        player.play();
        refresh.run();
    }

    void skip(String id, long delta) {
        State state = state(id);
        if (state != null) seek(id, state.position() + delta);
    }

    void seek(String id, long position) {
        Tile tile = tiles.get(id);
        if (tile == null || tile.audio == null) return;
        tile.position = Math.max(0, tile.duration > 0 ? Math.min(position, tile.duration) : position);
        if (selected == tile) player.seekTo(tile.position);
        refresh.run();
    }

    @Override public void onEvents(Player current, Player.Events events) {
        if (current != player) return;
        if (current.getPlayerError() != null) {
            downloads.playback(selected.id, Event.PLAYER_ERROR);
            ctx.message("Can't play this preview: " + current.getPlayerError().getErrorCodeName());
            dismiss(selected.id);
            return;
        }
        if (current.getPlaybackState() == Player.STATE_READY) downloads.playback(selected.id, Event.PLAYER_READY);
        if (current.isPlaying()) downloads.playback(selected.id, Event.PLAYING);
        if (current.getDuration() > 0) selected.duration = current.getDuration();
        if (current.getPlaybackState() == Player.STATE_ENDED) {
            Tile finished = selected;
            release();
            finished.position = 0;
        }
        update();
    }

    private void update() {
        main.removeCallbacks(tick);
        refresh.run();
        if (player != null && player.isPlaying()) main.postDelayed(tick, 550);
    }

    private void release() {
        main.removeCallbacks(tick);
        Looper.myQueue().removeIdleHandler(warmPlayer);
        if (idlePlayer != null) {
            idlePlayer.release();
            idlePlayer = null;
        }
        if (player != null) {
            selected.position = player.getCurrentPosition();
            player.removeListener(this);
            player.release();
            player = null;
            PlaybackFiles.LIVE.preview(null);
        }
        selected = null;
    }

    void dismiss(String id) {
        Tile tile = tiles.remove(id);
        if (tile == null) return;
        if (tile == selected) release();
        downloads.release(id);
        layout.run();
    }

    void stop() {
        if (tiles.isEmpty()) return;
        release();
        for (String id : tiles.keySet()) downloads.release(id);
        tiles.clear();
        layout.run();
    }
}
