package fm.akula.player;

import static org.junit.Assert.assertEquals;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import org.junit.Test;

public class FileLyricsTest {
    @Test public void decodesTwoLineLyricsWithoutIncludingTheDescription() throws Exception {
        ByteArrayOutputStream frame = new ByteArrayOutputStream();
        frame.write(new byte[]{3, 'e', 'n', 'g'});
        frame.write("demo\u0000Line one\nLine two".getBytes(StandardCharsets.UTF_8));
        assertEquals("Line one\nLine two", FileLyrics.unsynced(frame.toByteArray()));
    }

    @Test public void preservesUtf16EndianAcrossAnId3Description() throws Exception {
        ByteArrayOutputStream frame = new ByteArrayOutputStream();
        frame.write(new byte[]{1, 'e', 'n', 'g', -1, -2});
        frame.write("demo\u0000Gr\u00fcn".getBytes(StandardCharsets.UTF_16LE));
        assertEquals("Gr\u00fcn", FileLyrics.unsynced(frame.toByteArray()));
        assertEquals("", FileLyrics.unsynced(new byte[]{1, 'e', 'n', 'g', 0x41}));
    }
}
