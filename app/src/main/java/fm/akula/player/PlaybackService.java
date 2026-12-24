package fm.akula.player;

import android.app.PendingIntent;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import androidx.annotation.OptIn;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.session.MediaSession;
import androidx.media3.session.MediaSessionService;

public final class PlaybackService extends MediaSessionService {
    private MediaSession session;

    @OptIn(markerClass = UnstableApi.class)
    @Override public void onCreate() {
        super.onCreate();
        SharedPreferences prefs = getSharedPreferences("playback", MODE_PRIVATE);
        ExoPlayer player = new ExoPlayer.Builder(this)
                .setMediaSourceFactory(PlaybackFiles.LIVE.sources(this))
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
                .setHandleAudioBecomingNoisy(true)
                .setWakeMode(C.WAKE_MODE_LOCAL)
                .build();
        player.setRepeatMode(prefs.getInt("repeat", Player.REPEAT_MODE_OFF));
        player.setShuffleModeEnabled(prefs.getBoolean("shuffle", false));
        player.addListener(new Player.Listener() {
            @Override public void onMediaItemTransition(MediaItem item, int reason) {
                PlaybackFiles.LIVE.current(item == null ? null : item.localConfiguration == null
                        ? Uri.parse(item.mediaId) : item.localConfiguration.uri);
            }
            @Override public void onRepeatModeChanged(int mode) {
                prefs.edit().putInt("repeat", mode).apply();
            }
            @Override public void onShuffleModeEnabledChanged(boolean enabled) {
                prefs.edit().putBoolean("shuffle", enabled).apply();
            }
        });
        Intent open = new Intent(this, MainActivity.class)
                .setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent activity = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE);
        session = new MediaSession.Builder(this, player).setSessionActivity(activity).build();
        SleepTimer.LIVE.attach(player);
        PlaybackFiles.LIVE.current(null);
    }

    @Override public MediaSession onGetSession(MediaSession.ControllerInfo controller) {
        return session;
    }

    @Override public void onDestroy() {
        if (session != null) {
            SleepTimer.LIVE.detach();
            session.getPlayer().release();
            session.release();
            session = null;
            PlaybackFiles.LIVE.current(null);
        }
        super.onDestroy();
    }
}
