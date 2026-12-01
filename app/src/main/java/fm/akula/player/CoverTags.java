package fm.akula.player;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Locale;

/** Embeds a JPEG front cover in Ogg (Opus/Vorbis), FLAC, MP3 (ID3v2.3/2.4) and MP4 audio without re-encoding the audio. */
final class CoverTags {
    // Android's ID3 reader skips tags larger than 3 MB.
    private static final int LIMIT = 16 * 1024 * 1024, ID3_LIMIT = 3 * 1024 * 1024, BUFFER = 64 * 1024;
    private static final List<String> COVER_KEYS = Arrays.asList("METADATA_BLOCK_PICTURE", "COVERART", "COVERARTMIME");
    private static final int[] CRC = new int[256];
    static {
        for (int i = 0; i < 256; i++) {
            int r = i << 24;
            for (int bit = 0; bit < 8; bit++) r = (r & 0x80000000) != 0 ? (r << 1) ^ 0x04C11DB7 : r << 1;
            CRC[i] = r;
        }
    }
    private CoverTags() {}

    /** A layout this class does not rewrite. */
    private static final class Unsupported extends IOException {}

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
        byte[] head = new byte[8];
        try (DataInputStream input = new DataInputStream(new FileInputStream(in))) { input.readFully(head); }
        catch (EOFException e) { return false; }
        boolean ogg = is(head, 0, "OggS"), flac = is(head, 0, "fLaC"), id3 = is(head, 0, "ID3");
        if (!ogg && !flac && !id3 && !is(head, 4, "ftyp")) return false;
        boolean written = false;
        try {
            if (ogg) ogg(in, out, picture(jpeg, width, height));
            else if (flac) flac(in, out, picture(jpeg, width, height));
            else if (id3) id3(in, out, jpeg);
            else mp4(in, out, jpeg);
            written = true;
            return true;
        } catch (Unsupported | EOFException e) {
            return false;
        } finally {
            if (!written) Files.deleteIfExists(out.toPath());
        }
    }

    private static void ogg(File in, File out, byte[] picture) throws IOException {
        try (DataInputStream input = new DataInputStream(new BufferedInputStream(new FileInputStream(in), BUFFER));
             OutputStream output = new BufferedOutputStream(new FileOutputStream(out), BUFFER)) {
            byte[] first = page(input);
            int segments = first[26] & 0xff, body = 27 + segments;
            // The identification header must be the only packet on the first page.
            if (first[5] != 2 || segments == 0 || (first[body - 1] & 0xff) == 255) throw new Unsupported();
            for (int i = 27; i < body - 1; i++) if ((first[i] & 0xff) != 255) throw new Unsupported();
            boolean opus = is(first, body, "OpusHead");
            if (!opus && !is(first, body, "\u0001vorbis")) throw new Unsupported();
            int serial = le(first).getInt(14), headers = opus ? 1 : 2, oldPages = 0, total = 0;
            output.write(first);
            List<byte[]> packets = new ArrayList<>();
            ByteArrayOutputStream packet = new ByteArrayOutputStream();
            boolean open = false;
            while (packets.size() < headers) {
                byte[] page = page(input);
                oldPages++;
                if (le(page).getInt(14) != serial || (page[5] & 6) != 0 || ((page[5] & 1) != 0) != open) throw new Unsupported();
                int count = page[26] & 0xff;
                for (int i = 0, at = 27 + count; i < count; i++) {
                    if (packets.size() == headers) throw new Unsupported();
                    int length = page[27 + i] & 0xff;
                    if ((total += length) > LIMIT) throw new Unsupported();
                    packet.write(page, at, length);
                    at += length;
                    open = length == 255;
                    if (!open) { packets.add(packet.toByteArray()); packet.reset(); }
                }
            }
            packets.set(0, comments(packets.get(0), opus ? "OpusTags" : "\u0003vorbis", !opus, picture));
            int shift = paginate(output, packets, serial, le(first).getInt(18) + 1) - oldPages;
            for (byte[] page; (page = next(input)) != null; ) {
                if (le(page).getInt(14) != serial || (page[5] & 2) != 0) throw new Unsupported();
                if (shift != 0) { le(page).putInt(18, le(page).getInt(18) + shift); seal(page); }
                output.write(page);
            }
        }
    }

    /**
     * Drops the covers from a Vorbis comment list that follows {@code magic}, then appends the FLAC picture block
     * unless it is null. A framed list must end with Vorbis's framing bit.
     */
    private static byte[] comments(byte[] packet, String magic, boolean framed, byte[] picture) throws Unsupported {
        if (!is(packet, 0, magic)) throw new Unsupported();
        int vendor = magic.length(), at = vendor + 4 + field(packet, vendor, 1), count = field(packet, at, 4), kept = 0;
        ByteArrayOutputStream comments = new ByteArrayOutputStream();
        int end = at + 4;
        for (int i = 0; i < count; i++) {
            int length = field(packet, end, 1), start = end + 4, key = start;
            while (key < start + length && packet[key] != '=') key++;
            String name = new String(packet, start, key - start, StandardCharsets.US_ASCII).toUpperCase(Locale.ROOT);
            if (!COVER_KEYS.contains(name)) { comments.write(packet, end, 4 + length); kept++; }
            end = start + length;
        }
        if (framed && (end == packet.length || (packet[end] & 1) == 0)) throw new Unsupported();
        if (picture != null) {
            byte[] cover = ("METADATA_BLOCK_PICTURE=" + Base64.getEncoder().encodeToString(picture)).getBytes(StandardCharsets.US_ASCII);
            comments.write(le(new byte[4]).putInt(cover.length).array(), 0, 4);
            comments.write(cover, 0, cover.length);
            kept++;
        }
        long size = at + 4L + comments.size() + packet.length - end;
        if (size > LIMIT) throw new Unsupported();
        return ByteBuffer.allocate((int) size).order(ByteOrder.LITTLE_ENDIAN)
                .put(packet, 0, at).putInt(kept).put(comments.toByteArray()).put(packet, end, packet.length - end).array();
    }

    /** Reads a little-endian count of {@code unit}-byte items that must fit in the rest of the packet. */
    private static int field(byte[] packet, int at, int unit) throws Unsupported {
        if (at > packet.length - 4) throw new Unsupported();
        long value = le(packet).getInt(at) & 0xffffffffL;
        if (value > (packet.length - at - 4) / unit) throw new Unsupported();
        return (int) value;
    }

    /** Writes header packets on fresh pages, ending the last page with the last packet. Returns the page count. */
    private static int paginate(OutputStream out, List<byte[]> packets, int serial, int sequence) throws IOException {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        byte[] lacing = new byte[255];
        int segments = 0, pages = 0;
        boolean continued = false, ended = false;
        for (int p = 0; p < packets.size(); p++) {
            byte[] packet = packets.get(p);
            for (int at = 0, length = 255; length == 255; at += length) {
                length = Math.min(255, packet.length - at);
                lacing[segments++] = (byte) length;
                body.write(packet, at, length);
                ended |= length < 255;
                if (segments < 255 && (length == 255 || p < packets.size() - 1)) continue;
                byte[] page = ByteBuffer.allocate(27 + segments + body.size()).order(ByteOrder.LITTLE_ENDIAN)
                        .put("OggS".getBytes(StandardCharsets.US_ASCII)).put((byte) 0).put((byte) (continued ? 1 : 0))
                        .putLong(ended ? 0 : -1).putInt(serial).putInt(sequence + pages++).putInt(0).put((byte) segments)
                        .put(lacing, 0, segments).put(body.toByteArray()).array();
                seal(page);
                out.write(page);
                continued = length == 255;
                ended = false;
                segments = 0;
                body.reset();
            }
        }
        return pages;
    }

    private static byte[] page(DataInputStream in) throws IOException {
        byte[] page = next(in);
        if (page == null) throw new EOFException();
        return page;
    }

    /** Reads one page and verifies its checksum, or returns null at the end of the stream. */
    private static byte[] next(DataInputStream in) throws IOException {
        int first = in.read();
        if (first < 0) return null;
        byte[] head = new byte[27 + 255];
        head[0] = (byte) first;
        in.readFully(head, 1, 26);
        if (!is(head, 0, "OggS") || head[4] != 0) throw new Unsupported();
        int segments = head[26] & 0xff, length = 27 + segments;
        in.readFully(head, 27, segments);
        for (int i = 27; i < 27 + segments; i++) length += head[i] & 0xff;
        byte[] page = Arrays.copyOf(head, length);
        in.readFully(page, 27 + segments, length - 27 - segments);
        int stored = le(page).getInt(22);
        if (seal(page) != stored) throw new Unsupported();
        return page;
    }

    /** Stores and returns the page checksum. */
    private static int seal(byte[] page) {
        le(page).putInt(22, 0);
        int crc = crc(0, page, 0, page.length);
        le(page).putInt(22, crc);
        return crc;
    }

    /** A FLAC picture block for a JPEG front cover. */
    private static byte[] picture(byte[] jpeg, int width, int height) {
        byte[] mime = "image/jpeg".getBytes(StandardCharsets.US_ASCII);
        return ByteBuffer.allocate(32 + mime.length + jpeg.length).putInt(3).putInt(mime.length).put(mime).putInt(0)
                .putInt(width).putInt(height).putInt(24).putInt(0).putInt(jpeg.length).put(jpeg).array();
    }

    /** Replaces the PICTURE blocks and comment covers in FLAC metadata with one front cover, placed before any padding. */
    private static void flac(File in, File out, byte[] picture) throws IOException {
        if (picture.length > 0xffffff) throw new Unsupported();
        try (RandomAccessFile file = new RandomAccessFile(in, "r")) {
            List<byte[]> blocks = new ArrayList<>();
            int padding = -1, total = 0;
            file.seek(4);
            for (boolean last = false; !last; ) {
                int header = file.readInt(), type = header >>> 24 & 0x7f, length = header & 0xffffff;
                last = header < 0;
                if (blocks.isEmpty() != (type == 0) || type == 0 && length != 34 || type == 127 || (total += length) > LIMIT)
                    throw new Unsupported();
                byte[] body = new byte[length];
                file.readFully(body);
                if (type == 1 && padding < 0) padding = blocks.size();
                if (type != 6) blocks.add(flacBlock(type, type == 4 ? comments(body, "", false, null) : body));
            }
            long audio = file.getFilePointer();
            if ((file.readUnsignedShort() & 0xfffe) != 0xfff8) throw new Unsupported();
            blocks.add(padding < 0 ? blocks.size() : padding, flacBlock(6, picture));
            blocks.get(blocks.size() - 1)[0] |= 0x80;
            try (OutputStream output = new BufferedOutputStream(new FileOutputStream(out), BUFFER)) {
                output.write("fLaC".getBytes(StandardCharsets.US_ASCII));
                for (byte[] block : blocks) output.write(block);
                copy(file, audio, file.length() - audio, output);
            }
        }
    }

    private static byte[] flacBlock(int type, byte[] body) {
        return ByteBuffer.allocate(4 + body.length).putInt(type << 24 | body.length).put(body).array();
    }

    /** Replaces the APIC frames of an ID3v2.3 or v2.4 tag that precedes MPEG audio with one front cover. */
    private static void id3(File in, File out, byte[] jpeg) throws IOException {
        try (RandomAccessFile file = new RandomAccessFile(in, "r")) {
            byte[] header = new byte[10];
            file.readFully(header);
            int version = header[3], size = syncsafe(header, 6), at = 0;
            // Flags would mean unsynchronisation, an extended header or a footer.
            if (version != 3 && version != 4 || header[5] != 0 || size > LIMIT) throw new Unsupported();
            byte[] tag = new byte[size];
            file.readFully(tag);
            // MPEG audio frame sync, ruling out ADTS AAC whose layer bits are zero.
            int sync = file.readUnsignedShort();
            if ((sync & 0xffe0) != 0xffe0 || (sync & 0x18) == 0x08 || (sync & 0x06) == 0) throw new Unsupported();
            ByteArrayOutputStream frames = new ByteArrayOutputStream();
            while (at < size && tag[at] != 0) {
                // ASPI holds an absolute file offset.
                if (size - at < 10 || !fourcc(tag, at).matches("[A-Z0-9]{4}") || is(tag, at, "ASPI")) throw new Unsupported();
                int length = version == 4 ? syncsafe(tag, at + 4) : ByteBuffer.wrap(tag).getInt(at + 4);
                if (length < 0 || length > size - at - 10) throw new Unsupported();
                if (!is(tag, at, "APIC")) frames.write(tag, at, 10 + length);
                at += 10 + length;
            }
            for (int i = at; i < size; i++) if (tag[i] != 0) throw new Unsupported();
            int length = 14 + jpeg.length, total = frames.size() + 10 + length + size - at;
            if (jpeg.length > ID3_LIMIT || total > ID3_LIMIT) throw new Unsupported();
            try (OutputStream output = new BufferedOutputStream(new FileOutputStream(out), BUFFER)) {
                output.write(ByteBuffer.allocate(10).put(header, 0, 6).putInt(syncsafe(total)).array());
                frames.writeTo(output);
                output.write(ByteBuffer.allocate(24).put("APIC".getBytes(StandardCharsets.US_ASCII))
                        .putInt(version == 4 ? syncsafe(length) : length).putShort((short) 0).put((byte) 0)
                        .put("image/jpeg".getBytes(StandardCharsets.US_ASCII)).put(new byte[]{0, 3, 0}).array());
                output.write(jpeg);
                output.write(new byte[size - at]);
                copy(file, 10L + size, file.length() - 10 - size, output);
            }
        }
    }

    private static int syncsafe(byte[] b, int at) throws Unsupported {
        int value = 0;
        for (int i = at; i < at + 4; i++) {
            if (b[i] < 0) throw new Unsupported();
            value = value << 7 | b[i];
        }
        return value;
    }

    private static int syncsafe(int value) {
        return (value & 0xfe00000) << 3 | (value & 0x1fc000) << 2 | (value & 0x3f80) << 1 | value & 0x7f;
    }

    private static void mp4(File in, File out, byte[] jpeg) throws IOException {
        try (RandomAccessFile file = new RandomAccessFile(in, "r")) {
            long length = file.length(), moovAt = -1, moovSize = 0;
            int moovHeader = 8;
            byte[] head = new byte[8];
            for (long at = 0; at < length; ) {
                if (length - at < 8) throw new Unsupported();
                file.seek(at);
                file.readFully(head);
                String type = fourcc(head, 4);
                long size = ByteBuffer.wrap(head).getInt() & 0xffffffffL;
                int header = 8;
                if (size == 1) { size = file.readLong(); header = 16; }
                else if (size == 0 && !type.equals("moov")) size = length - at;
                if (size < header || size > length - at || type.equals("moof") || type.equals("mfra")) throw new Unsupported();
                if (type.equals("moov")) {
                    if (moovAt >= 0 || size > LIMIT) throw new Unsupported();
                    moovAt = at; moovSize = size; moovHeader = header;
                }
                at += size;
            }
            if (moovAt < 0) throw new Unsupported();
            byte[] moov = new byte[(int) moovSize];
            file.seek(moovAt);
            file.readFully(moov);
            moov = splice(moov, moovHeader, moovAt + moovSize, jpeg);
            try (OutputStream output = new BufferedOutputStream(new FileOutputStream(out), BUFFER)) {
                copy(file, 0, moovAt, output);
                output.write(moov);
                copy(file, moovAt + moovSize, length - moovAt - moovSize, output);
            }
        }
    }

    /** Puts the cover in moov/udta/meta/ilst and moves chunk offsets that point past moov by the size change. */
    private static byte[] splice(byte[] moov, int header, long end, byte[] jpeg) throws IOException {
        ByteBuffer m = ByteBuffer.wrap(moov);
        List<Integer> tables = new ArrayList<>();
        int udta = -1;
        for (int box : children(moov, header, moov.length)) {
            String type = fourcc(moov, box + 4);
            if (type.equals("mvex") || type.equals("udta") && udta >= 0) throw new Unsupported();
            if (type.equals("udta")) udta = box;
            if (!type.equals("trak")) continue;
            int stbl = box;
            for (String level : new String[]{"mdia", "minf", "stbl"}) stbl = need(find(moov, stbl, 0, level));
            for (int table : children(moov, stbl + 8, stbl + m.getInt(stbl))) {
                String kind = fourcc(moov, table + 4);
                if (kind.equals("saio")) throw new Unsupported();
                if (kind.equals("stco") || kind.equals("co64")) tables.add(table);
            }
        }
        byte[] covr = box("covr", box("data", ByteBuffer.allocate(8).putInt(13).putInt(0).array(), jpeg));
        int from, to;
        byte[] insert;
        int[] grown;
        if (udta < 0) {
            from = to = moov.length; insert = box("udta", meta(covr)); grown = new int[]{0};
        } else {
            int meta = find(moov, udta, 0, "meta");
            if (meta < 0) {
                from = to = udta + m.getInt(udta); insert = meta(covr); grown = new int[]{0, udta};
            } else {
                // Only the ISO full box with the iTunes handler; QuickTime's meta has no version and flags.
                if (m.getInt(meta) < 12 || m.getInt(meta + 8) != 0) throw new Unsupported();
                int hdlr = find(moov, meta, 4, "hdlr"), ilst = find(moov, meta, 4, "ilst");
                if (hdlr < 0 || m.getInt(hdlr) < 20 || !fourcc(moov, hdlr + 16).equals("mdir")) throw new Unsupported();
                if (ilst < 0) {
                    from = to = meta + m.getInt(meta); insert = box("ilst", covr);
                } else {
                    ByteArrayOutputStream items = new ByteArrayOutputStream();
                    for (int item : children(moov, ilst + 8, ilst + m.getInt(ilst)))
                        if (!fourcc(moov, item + 4).equals("covr")) items.write(moov, item, m.getInt(item));
                    items.write(covr);
                    from = ilst; to = ilst + m.getInt(ilst); insert = box("ilst", items.toByteArray());
                }
                grown = new int[]{0, udta, meta};
            }
        }
        int delta = insert.length - (to - from);
        for (int table : tables) {
            boolean wide = fourcc(moov, table + 4).equals("co64");
            long entries = m.getInt(table) < 16 ? -1 : m.getInt(table + 12) & 0xffffffffL;
            if (entries < 0 || entries > (m.getInt(table) - 16) / (wide ? 8 : 4)) throw new Unsupported();
            for (int i = 0, at = table + 16; i < entries; i++, at += wide ? 8 : 4) {
                long offset = wide ? m.getLong(at) : m.getInt(at) & 0xffffffffL;
                if (offset < end) continue;
                offset += delta;
                if (wide) m.putLong(at, offset);
                else if (offset >>> 32 != 0) throw new Unsupported();
                else m.putInt(at, (int) offset);
            }
        }
        byte[] spliced = new byte[moov.length + delta];
        System.arraycopy(moov, 0, spliced, 0, from);
        System.arraycopy(insert, 0, spliced, from, insert.length);
        System.arraycopy(moov, to, spliced, from + insert.length, moov.length - to);
        ByteBuffer s = ByteBuffer.wrap(spliced);
        for (int box : grown) {
            if (box == 0 && header == 16) s.putLong(8, s.getLong(8) + delta);
            else s.putInt(box, s.getInt(box) + delta);
        }
        return spliced;
    }

    /** A meta box with the iTunes handler and an ilst that holds only the cover. */
    private static byte[] meta(byte[] covr) {
        byte[] handler = ByteBuffer.allocate(25).putInt(0).putInt(0).put("mdirappl".getBytes(StandardCharsets.US_ASCII))
                .putInt(0).putInt(0).put((byte) 0).array();
        return box("meta", new byte[4], box("hdlr", handler), box("ilst", covr));
    }

    private static byte[] box(String type, byte[]... parts) {
        int size = 8;
        for (byte[] part : parts) size += part.length;
        ByteBuffer box = ByteBuffer.allocate(size).putInt(size).put(type.getBytes(StandardCharsets.US_ASCII));
        for (byte[] part : parts) box.put(part);
        return box.array();
    }

    /** Offset of the only child of {@code type} in the box, or -1. Children start {@code skip} bytes into the body. */
    private static int find(byte[] b, int box, int skip, String type) throws Unsupported {
        int found = -1;
        for (int child : children(b, box + 8 + skip, box + ByteBuffer.wrap(b).getInt(box))) {
            if (!fourcc(b, child + 4).equals(type)) continue;
            if (found >= 0) throw new Unsupported();
            found = child;
        }
        return found;
    }

    /** Offsets of the boxes that exactly fill [from, to). Nested boxes must have 32-bit sizes. */
    private static List<Integer> children(byte[] b, int from, int to) throws Unsupported {
        List<Integer> boxes = new ArrayList<>();
        for (int at = from; at < to; ) {
            int size = to - at < 8 ? 0 : ByteBuffer.wrap(b).getInt(at);
            if (size < 8 || size > to - at) throw new Unsupported();
            boxes.add(at);
            at += size;
        }
        return boxes;
    }

    private static int need(int box) throws Unsupported {
        if (box < 0) throw new Unsupported();
        return box;
    }

    private static void copy(RandomAccessFile file, long from, long length, OutputStream out) throws IOException {
        byte[] buffer = new byte[BUFFER];
        file.seek(from);
        for (long left = length; left > 0; ) {
            int n = (int) Math.min(buffer.length, left);
            file.readFully(buffer, 0, n);
            out.write(buffer, 0, n);
            left -= n;
        }
    }

    private static boolean is(byte[] b, int at, String text) {
        if (at < 0 || at > b.length - text.length()) return false;
        for (int i = 0; i < text.length(); i++) if (b[at + i] != (byte) text.charAt(i)) return false;
        return true;
    }

    private static String fourcc(byte[] b, int at) { return new String(b, at, 4, StandardCharsets.ISO_8859_1); }

    private static ByteBuffer le(byte[] b) { return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN); }

    /** Ogg page checksum: CRC-32 with polynomial 0x04C11DB7, MSB first, no reflection and no final XOR. */
    static int crc(int crc, byte[] data, int offset, int length) {
        for (int i = offset; i < offset + length; i++) crc = (crc << 8) ^ CRC[((crc >>> 24) ^ data[i]) & 0xff];
        return crc;
    }
}
