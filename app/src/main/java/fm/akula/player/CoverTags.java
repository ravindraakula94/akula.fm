package fm.akula.player;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

/** Embeds a JPEG front cover in Ogg (Opus/Vorbis) and MP4 audio without re-encoding the audio. */
final class CoverTags {
    private static final int[] CRC = new int[256];
    static {
        for (int i = 0; i < 256; i++) {
            int r = i << 24;
            for (int bit = 0; bit < 8; bit++) r = (r & 0x80000000) != 0 ? (r << 1) ^ 0x04C11DB7 : r << 1;
            CRC[i] = r;
        }
    }
    private CoverTags() {}

    /** Rewrites {@code audio} with the cover. Returns false, leaving the file untouched, for unsupported layouts. */
    static boolean embed(File audio, byte[] jpeg, int width, int height) throws IOException {
        File temp = new File(audio.getPath() + ".cover");
        try {
            if (!write(audio, temp, jpeg, width, height)) return false;
            Files.move(temp.toPath(), audio.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            return true;
        } finally {
            Files.deleteIfExists(temp.toPath());
        }
    }

    /** Writes a copy of {@code in} that carries the cover to {@code out}. Returns false for unsupported layouts. */
    static boolean write(File in, File out, byte[] jpeg, int width, int height) throws IOException {
        return false;
    }

    /** Ogg page checksum: CRC-32 with polynomial 0x04C11DB7, MSB first, no reflection and no final XOR. */
    static int crc(int crc, byte[] data, int offset, int length) {
        for (int i = offset; i < offset + length; i++) crc = (crc << 8) ^ CRC[((crc >>> 24) ^ data[i]) & 0xff];
        return crc;
    }
}
