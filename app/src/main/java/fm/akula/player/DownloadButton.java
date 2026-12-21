package fm.akula.player;

import android.content.res.ColorStateList;
import android.graphics.Color;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.ProgressBar;
import java.util.function.Consumer;

final class DownloadButton extends FrameLayout {
    private final ImageView icon;
    private final ProgressBar ring;
    private YouTube.Video video;
    private DownloadQueue.State state;

    DownloadButton(Ui ui, Consumer<YouTube.Video> onDownload) {
        super(ui.ctx);
        setMinimumWidth(ui.dp(48));
        setMinimumHeight(ui.dp(48));
        setFocusable(true);
        setBackground(ui.press(Color.TRANSPARENT, 24));
        setOnClickListener(v -> { if (isEnabled()) onDownload.accept(video); });

        // Android's circular style is indeterminate-only. Give a switchable bar two circular drawables.
        ring = new ProgressBar(ui.ctx, null, android.R.attr.progressBarStyleHorizontal);
        ring.setProgressDrawable(new Glyph(ui.dp(38), Glyph.Mark.DOWNLOAD_RING, Ui.MINT));
        ring.setIndeterminateDrawable(new ProgressBar(ui.ctx).getIndeterminateDrawable());
        ring.setIndeterminateTintList(ColorStateList.valueOf(Ui.MINT));
        ring.setMax(1000);
        ring.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        addView(ring, new LayoutParams(ui.dp(38), ui.dp(38), Gravity.CENTER));
        icon = ui.marker(Glyph.Mark.DOWNLOAD, 23, Ui.MINT);
        addView(icon, new LayoutParams(ui.dp(48), ui.dp(48), Gravity.CENTER));
    }

    @Override public CharSequence getAccessibilityClassName() { return ImageButton.class.getName(); }

    void bind(YouTube.Video video, DownloadQueue.Status status, boolean previewLoading) {
        DownloadQueue.State next = status == null ? null : status.state();
        if (this.video != video || state != next) {
            this.video = video;
            state = next;
            if (state == null) show(Glyph.Mark.DOWNLOAD, "Download ", true);
            else switch (state) {
                case QUEUED -> show(Glyph.Mark.QUEUED, "Queued ", false);
                case ACTIVE -> show(null, "Downloading ", false);
                case SAVED -> show(Glyph.Mark.SAVED, "Saved ", false);
                case FAILED -> show(Glyph.Mark.REFRESH, "Retry ", true);
            }
            boolean active = state == DownloadQueue.State.ACTIVE;
            ring.setVisibility(active ? VISIBLE : INVISIBLE);
            if (!active) ring.setIndeterminate(false);
        }
        if (state == DownloadQueue.State.ACTIVE) {
            // The play control already spins while buffering this same transfer.
            ring.setIndeterminate(status.progress() < 0 && !previewLoading);
            if (!ring.isIndeterminate()) ring.setProgress(Math.max(0, status.progress()));
        }
    }

    private void show(Glyph.Mark mark, String action, boolean enabled) {
        icon.setVisibility(mark == null ? INVISIBLE : VISIBLE);
        if (mark != null) ((Glyph) icon.getDrawable()).set(mark, Ui.MINT);
        setContentDescription(action + video.title());
        setEnabled(enabled);
    }
}
