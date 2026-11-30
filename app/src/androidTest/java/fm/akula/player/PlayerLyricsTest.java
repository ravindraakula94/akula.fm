package fm.akula.player;

import static org.junit.Assert.*;

import android.graphics.drawable.Drawable;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import androidx.test.core.app.ActivityScenario;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;

public class PlayerLyricsTest {
    @Test public void refreshKeepsReadingPositionAndReturningToArtKeepsTheSleeve() {
        try (ActivityScenario<MainActivity> app = ActivityScenario.launch(MainActivity.class)) {
            app.onActivity(activity -> {
                Ui ui = new Ui(activity);
                ImageView art = ui.cover(18);
                Drawable sleeve = art.getDrawable();
                PlayerBar.CoverPanel panel = new PlayerBar.CoverPanel(ui, art, ui.dp(300), () -> {});
                LinearLayout body = ui.col();
                body.addView(panel.modes);
                body.addView(art, ui.dp(180), ui.dp(180));
                body.addView(panel.reader, Ui.MATCH, ui.dp(140));
                String lines = String.join("\n", Collections.nCopies(40, "Original test line."));
                panel.bind("one", new AutoLyrics.Text(lines, "Test source"));
                assertTrue(panel.artMode.isSelected());
                assertEquals(View.GONE, panel.reader.getVisibility());
                panel.lyricsMode.performClick();
                assertEquals(lines, panel.verse.getText().toString());
                assertEquals("Test source", panel.source.getText().toString());
                int width = ui.dp(300);
                body.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
                body.layout(0, 0, width, body.getMeasuredHeight());
                panel.reader.scrollTo(0, ui.dp(70));
                assertTrue(panel.reader.getScrollY() > 0);
                int position = panel.reader.getScrollY();
                panel.bind("one", new AutoLyrics.Text(lines, "Test source"));
                assertTrue(panel.lyricsMode.isSelected());
                assertEquals(position, panel.reader.getScrollY());
                panel.bind("one", new AutoLyrics.Text(lines, "Updated source"));
                assertTrue(panel.lyricsMode.isSelected());
                assertEquals(position, panel.reader.getScrollY());
                assertEquals("Updated source", panel.source.getText().toString());
                panel.artMode.performClick();
                panel.bind("one", new AutoLyrics.Text(lines, "Updated source"));
                assertTrue(panel.artMode.isSelected());
                assertEquals(View.VISIBLE, art.getVisibility());
                assertSame(sleeve, art.getDrawable());
            });
        }
    }

    @Test public void skipDuringClickAndUnavailableResultsCannotShowOldWords() {
        try (ActivityScenario<MainActivity> app = ActivityScenario.launch(MainActivity.class)) {
            app.onActivity(activity -> {
                Ui ui = new Ui(activity);
                AtomicReference<Runnable> refresh = new AtomicReference<>(() -> {});
                PlayerBar.CoverPanel panel = new PlayerBar.CoverPanel(ui, ui.cover(18), ui.dp(300),
                        () -> refresh.get().run());
                AutoLyrics.Text first = new AutoLyrics.Text("First fixture", "First source");
                AutoLyrics.Text second = new AutoLyrics.Text("Second fixture", "Second source");
                panel.bind("one", first);
                assertEquals(View.VISIBLE, panel.modes.getVisibility());
                refresh.set(() -> panel.bind("two", second));
                panel.lyricsMode.performClick();
                assertTrue(panel.artMode.isSelected());
                assertEquals(View.GONE, panel.reader.getVisibility());
                panel.lyricsMode.performClick();
                assertTrue(panel.lyricsMode.isSelected());
                assertEquals(second.body(), panel.verse.getText().toString());
                refresh.set(() -> {});
                panel.bind("one", first);
                assertTrue(panel.artMode.isSelected());
                panel.lyricsMode.performClick();
                panel.bind("one", null);
                assertTrue(panel.artMode.isSelected());
                assertEquals(View.GONE, panel.reader.getVisibility());
                assertEquals(View.GONE, panel.modes.getVisibility());
                assertEquals("", panel.verse.getText().toString());
                assertEquals("", panel.source.getText().toString());
                panel.bind("two", new AutoLyrics.Text(" \n ", "Test source"));
                assertEquals(View.GONE, panel.modes.getVisibility());
                panel.bind("two", second);
                panel.lyricsMode.performClick();
                panel.bind(null, null);
                assertEquals(View.GONE, panel.modes.getVisibility());
                assertEquals(View.GONE, panel.reader.getVisibility());
            });
        }
    }
}
