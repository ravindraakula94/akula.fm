package fm.akula.player;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import androidx.media3.common.Timeline;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.ExoPlayer;
import java.util.stream.LongStream;

/**
 * Stops the music once, at the end of the song that's playing when the chosen time is up. If that song would go on for
 * over five minutes more, it stops in the middle of it, right on time. Nothing is saved, so it can't carry over to
 * another night. The service's player and the screens share it on the main thread, as they share {@link PlaybackFiles#LIVE}.
 */
@OptIn(markerClass = UnstableApi.class)
class SleepTimer implements Player.Listener {
    static final SleepTimer LIVE = new SleepTimer();
    static final long MINUTE = 60_000;
    /** A choice instead of a time: the end of the last song in the queue. */
    static final long END = Long.MAX_VALUE;
    private static final long LONGEST = 120 * MINUTE, LATE = 5 * MINUTE, FADE = MINUTE, FORGET = 30 * MINUTE, UNKNOWN = C.TIME_UNSET;
    private static final float QUIET = .4f, STEP = .04f;

    /**
     * How many songs will play, counting the current one, and the last of them. While a length on the way is unknown
     * they are 0 and null. {@code left} is the music left, and {@code cut} is whether it stops in the middle of a song.
     */
    record Plan(int songs, MediaItem last, long left, boolean cut) {}

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Timeline.Window window = new Timeline.Window();
    private Runnable watcher = () -> {};
    private ExoPlayer player;
    private boolean on, toEnd;      // toEnd means that END was chosen.
    private boolean cut;            // It stops when asked runs out, instead of when the last song ends.
    private boolean again, jumped;  // The stop has to be worked out again, and whether that's because of a skip or a seek.
    private boolean over;           // The current song had already ended when that was done, so it isn't counted.
    private int songs;              // Songs still to play, or 0 while that's unknown.
    private long asked, since;      // What was left of the chosen time at since, which is 0 while nothing plays.
    private long spare, whole;      // How much before that time a song may end, and all the music left when it was set.
    private long paused, ends;      // The phone's time when the music paused, or 0, and when it will stop.
    private Object finale;          // The queue's own ID for its last song, if toEnd.

    void attach(ExoPlayer live) {
        player = live;
        player.addListener(this);
        settle();
    }
    void detach() {
        if (player == null) return;
        on = false;
        player.removeListener(this);
        main.removeCallbacksAndMessages(null);
        player = null;
        watcher.run();
    }
    /** {@code next} runs when what the timer shows may have changed. */
    void watch(Runnable next) { watcher = next; }

    long now() { return System.currentTimeMillis(); }
    /** The phone's clock, held still while the music is paused so that the minutes left don't change. */
    long clock() { return paused > 0 ? paused : now(); }
    boolean waiting() { return paused > 0; }
    boolean on() { return on && (paused == 0 || now() - paused < FORGET); }

    /** Off, then the times to choose from. If the music runs out, {@link #END} replaces all that would play to its end. */
    long[] times() {
        Plan all = follow(LONGEST, Integer.MAX_VALUE, finished());
        boolean runsOut = all.songs > 0 && all.left < LONGEST;
        LongStream.Builder times = LongStream.builder().add(0);
        for (int minutes = 5; minutes <= 120; minutes += minutes < 60 ? 5 : 10) {
            Plan plan = plan(minutes * MINUTE);
            if (runsOut && plan.songs == all.songs && !plan.cut) break;
            times.add(minutes * MINUTE);
        }
        return (runsOut ? times.add(END) : times).build().toArray();
    }
    /** What choosing {@code time} now would do. */
    Plan plan(long time) {
        Plan all = time == END ? follow(LONGEST, Integer.MAX_VALUE, finished()) : null;
        if (all != null && all.songs > 0) return all;
        long most = Math.min(time, LONGEST);
        return near(most, spare(most), finished());
    }
    /** What will happen. */
    Plan plan() {
        Plan plan = follow(END, Math.max(1, songs), over);
        return cut ? new Plan(songs, songs > 0 ? plan.last : null, Math.max(0, asked()), true) : plan;
    }
    /** Whether one song plays over and over, so there are plays to count instead of songs. */
    boolean looping() {
        return player != null && (player.getRepeatMode() == Player.REPEAT_MODE_ONE
                || player.getRepeatMode() == Player.REPEAT_MODE_ALL && player.getMediaItemCount() == 1);
    }

    /** Starts over with {@code time} of music, to the {@link #END}, or turns it off for 0. */
    void start(long time) {
        if (player == null) return;
        on = time > 0;
        if (on) {
            whole = plan(time).left;
            toEnd = time == END;
            asked = Math.min(time, LONGEST);
            spare = spare(asked);
            since = paused = ends = 0;
            finale = null;
            again = true;
            jumped = false;
        }
        settle();
    }

    /** When it stops, by the phone's clock. Tiny corrections are ignored, so a label can't flicker between two minutes. */
    long ends() {
        long end = clock() + plan().left;
        if (Math.abs(end - ends) > 1000) ends = end;
        return ends;
    }
    int minutes() { return minutes(ends()); }
    /** Minutes from now until {@code end}. They change only when the minute on the phone's clock does. */
    int minutes(long end) { return (int) Math.max(1, end / MINUTE - clock() / MINUTE); }
    /** How much of the timer has run down, from 0 to 1. */
    float spent() { return on() ? Math.max(0, 1 - plan().left / (float) Math.max(1, whole)) : 0; }

    /** A song that ends this much before the chosen time still counts as the one that's playing then. */
    private static long spare(long time) { return Math.min(30_000, time / 10); }
    private long asked() { return since == 0 ? asked : asked - (SystemClock.elapsedRealtime() - since); }
    private void ask(long left) {
        asked = left;
        since = player.isPlaying() ? SystemClock.elapsedRealtime() : 0;
    }
    private int after(int song) {
        return player.getCurrentTimeline().getNextWindowIndex(song, player.getRepeatMode(), player.getShuffleModeEnabled());
    }
    /** The player knows a length once it has opened the song. Until then the library's has to do. */
    private long length(int song) {
        long opened = player.getCurrentTimeline().getWindow(song, window).getDurationMs();
        Long listed = window.mediaItem.mediaMetadata.durationMs;
        return opened > 0 ? opened : listed != null && listed > 0 ? listed : UNKNOWN;
    }
    /** After stopping with a song, the player waits at its very end. The next play starts the one after it. */
    private boolean finished() {
        return player != null && player.getDuration() > 0 && player.getCurrentPosition() >= player.getDuration()
                && player.getPlaybackState() != Player.STATE_ENDED && after(player.getCurrentMediaItemIndex()) != C.INDEX_UNSET;
    }
    /** Follows the songs in playing order until {@code limit} is reached, the queue ends or there are {@code most} of them. */
    private Plan follow(long limit, int most, boolean skipCurrent) {
        Plan unknown = new Plan(0, null, 0, true);
        if (player == null || player.getCurrentTimeline().isEmpty()) return unknown;
        int song = player.getCurrentMediaItemIndex();
        long left = 0;
        if (skipCurrent && after(song) != C.INDEX_UNSET) song = after(song);
        // Playing a finished queue again starts its current song from the beginning.
        else if (player.getPlaybackState() != Player.STATE_ENDED) left = -player.getCurrentPosition();
        for (int count = 1; ; count++) {
            long length = length(song);
            if (length == UNKNOWN) return unknown;
            left = Math.max(0, left + length);
            int next = after(song);
            if (left >= limit || count == most || next == C.INDEX_UNSET)
                return new Plan(count, player.getMediaItemAt(song), left, false);
            song = next;
        }
    }
    /** Stops at the end of the song playing when {@code time} is up, or right on time if that's too late or unknown. */
    private Plan near(long time, long spare, boolean skipCurrent) {
        Plan plan = follow(time - spare, Integer.MAX_VALUE, skipCurrent);
        return plan.songs > 0 && plan.left <= time + LATE ? plan : new Plan(plan.songs, plan.last, time, true);
    }

    /** Works out where to stop from what's left of the chosen time. */
    private void aim() {
        over = finished();
        Plan plan = toEnd && player.getRepeatMode() == Player.REPEAT_MODE_OFF ? untilTheEnd() : null;
        if (plan == null && jumped && asked() < FADE) {
            // Skipping or seeking in the last minute means someone's awake, so it never stops right after that.
            plan = follow(0, 1, over);
            if (plan.songs == 0 || plan.left > LATE) {
                ask(LATE);
                plan = new Plan(plan.songs, plan.last, LATE, true);
            }
        }
        if (plan == null) plan = near(Math.max(0, asked()), spare, over);
        songs = plan.songs;
        cut = plan.cut;
    }
    /** To the end of the queue, or null if there's no telling when that is. */
    private Plan untilTheEnd() {
        Plan all = follow(END, Integer.MAX_VALUE, over);
        if (all.songs == 0) return null;
        Timeline queue = player.getCurrentTimeline();
        boolean same = false;
        for (int i = 0; i < queue.getWindowCount() && !same; i++) same = queue.getWindow(i, window).uid.equals(finale);
        toEnd = same || all.left <= LONGEST;
        if (!toEnd) {
            // Another queue, which could go on all night. The end is only offered up to two hours, so go by the time left.
            spare = spare(Math.max(0, asked()));
            return null;
        }
        // Remembered as this much music, in case repeat is turned on. Aiming halfway into the last song keeps it the last.
        ask(all.left);
        spare = (all.left - (all.songs == 1 ? 0 : follow(END, all.songs - 1, over).left)) / 2;
        finale = queue.getWindow(queue.getLastWindowIndex(player.getShuffleModeEnabled()), window).uid;
        return all;
    }

    /** Brings everything in line after the player or the timer has changed. */
    private void settle() {
        main.removeCallbacksAndMessages(null);
        int state = player.getPlaybackState();
        boolean playing = player.isPlaying();
        boolean waits = !player.getPlayWhenReady() || state == Player.STATE_IDLE || state == Player.STATE_ENDED
                || player.getPlaybackSuppressionReason() != Player.PLAYBACK_SUPPRESSION_REASON_NONE;
        boolean resumed = paused > 0 && !waits;
        on = on() && !player.getCurrentTimeline().isEmpty();
        if (playing != (since > 0)) ask(asked());
        paused = !waits ? 0 : paused > 0 ? paused : now();
        if (on && (again || songs == 0 && asked() >= FADE)) aim();
        again = jumped = false;
        if (on && cut && playing && asked() <= 0) {
            on = false;
            player.pause();
            return;  // This runs again once it has paused.
        }
        // At the end of a song the player stops by itself. Turning this on late in a song would make it buffer again.
        player.setPauseAtEndOfMediaItems(on && !cut && songs == 1 && !over);
        if (waits) {
            // The last of the sound may still be on its way out, so its volume mustn't change yet.
            main.postDelayed(() -> player.setVolume(volume()), 500);
            if (on) main.postDelayed(this::settle, paused + FORGET - now());
        } else if (resumed) player.setVolume(volume());
        if (playing) {
            main.postDelayed(this::step, 50);
            if (on && cut) main.postDelayed(this::settle, asked());
        }
        watcher.run();
    }
    /** Full until the last minute. That goes down to 40% if a song ends then anyway, or to silence if it's cut short. */
    private float volume() {
        if (!on) return 1;
        Plan plan = plan();
        float part = Math.min(1, plan.left / (float) FADE);
        return plan.cut ? part * part : (float) Math.pow(QUIET, 1 - part);
    }
    /** Moves the volume without a jump. The player's own wake lock keeps this on time while the screen is off. */
    private void step() {
        float volume = player.getVolume(), goal = volume();
        boolean near = Math.abs(goal - volume) <= STEP;
        player.setVolume(near ? goal : volume + Math.copySign(STEP, goal - volume));
        if (!near) main.postDelayed(this::step, 50);
        else if (on) main.postDelayed(this::step, Math.max(250, plan().left - FADE));
    }

    @Override public void onMediaItemTransition(MediaItem item, int reason) {
        // When a song ends by itself this only counts down, so the music stops where it was promised.
        boolean itself = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO || reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT;
        if (!itself) again = jumped = true;
        else if (over) again = true;
        else if (songs > 1) songs--;
    }
    @Override public void onPositionDiscontinuity(Player.PositionInfo from, Player.PositionInfo to, int reason) {
        if (reason == Player.DISCONTINUITY_REASON_SEEK) again = jumped = true;
    }
    @Override public void onTimelineChanged(Timeline queue, int reason) {
        if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) again = true;
    }
    @Override public void onRepeatModeChanged(int mode) { again = true; }
    @Override public void onShuffleModeEnabledChanged(boolean shuffled) { again = true; }
    @Override public void onPlaybackStateChanged(int state) { if (state == Player.STATE_ENDED) on = false; }
    @Override public void onPlayWhenReadyChanged(boolean play, int reason) {
        if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) on = false;
    }
    @Override public void onEvents(Player source, Player.Events events) {
        if (events.size() > 1 || !events.contains(Player.EVENT_VOLUME_CHANGED)) settle();
    }
}
