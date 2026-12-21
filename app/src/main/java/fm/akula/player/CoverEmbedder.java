package fm.akula.player;

import android.app.PendingIntent;
import android.app.RecoverableSecurityException;
import android.content.ContentResolver;
import android.content.Context;
import android.content.IntentSender;
import android.database.Cursor;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.util.Log;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Safely embeds a JPEG cover directly into an existing audio file. Tries fast lossless container rewriting
 * via {@link CoverTags} first, then falls back to shipped {@code libffmpeg.so} stream-copy embedding.
 */
final class CoverEmbedder {
    private static final String TAG = "AkulaCoverEdit";
    private static final int BUFFER = 64 * 1024;
    private static final long FFMPEG_TIMEOUT_SECONDS = 20L;
    private static final long SETTLE_TIMEOUT_MS = 8_000L;
    private static final int[] KEPT = {
            MediaMetadataRetriever.METADATA_KEY_DURATION,
            MediaMetadataRetriever.METADATA_KEY_TITLE,
            MediaMetadataRetriever.METADATA_KEY_ARTIST,
            MediaMetadataRetriever.METADATA_KEY_ALBUM,
            MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST,
            MediaMetadataRetriever.METADATA_KEY_COMPILATION
    };
    private static final String[] KEPT_NAMES = {
            "duration", "title", "artist", "album", "albumArtist", "compilation"
    };
    private static final Pattern AUDIO_EXT = Pattern.compile(
            "\\.(?:mp3|m4a|m4b|aac|flac|ogg|oga|opus|wav|wave|amr|alac|vorbis|wma|webm|mid|midi)$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern YOUTUBE_ID_SUFFIX = Pattern.compile("\\s*\\[[A-Za-z0-9_-]{11}\\]$");
    private static final Set<String> KNOWN_EXT = new HashSet<>(Arrays.asList(
            "mp3", "m4a", "m4b", "alac", "aac", "flac", "ogg", "oga", "opus", "wav", "wave", "wma", "webm"));

    enum Status { EMBEDDED, DEFERRED, NEEDS_CONSENT, UNSUPPORTED, FAILED }

    record Outcome(Status status, String message, IntentSender consent, Library.Source before, Library.Source after,
                   List<String> log) {
        Outcome {
            message = message == null ? "" : message;
            log = log == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(log));
        }
    }

    private CoverEmbedder() {}

    static Outcome deferred(Library.Source prior) {
        return new Outcome(Status.DEFERRED, "Cover saved in the app. It will be embedded when the player releases this song.",
                null, prior, prior, Collections.singletonList("Waiting for the audio file to be released."));
    }

    /** Builds a YouTube search query from ONLY the track's title, stripping file extensions and [videoId] suffixes. */
    static String searchQuery(Track track) {
        return track == null ? "" : searchQuery(track.title());
    }

    static String searchQuery(String title) {
        String cleaned = Library.clean(title);
        if (cleaned.isEmpty()) return "";
        String withoutExt = AUDIO_EXT.matcher(cleaned).replaceFirst("").trim();
        String withoutId = YOUTUBE_ID_SUFFIX.matcher(withoutExt).replaceFirst("").trim();
        if (!withoutId.isEmpty()) return withoutId;
        return withoutExt.isEmpty() ? cleaned : withoutExt;
    }

    /** Returns the shipped FFmpeg executable if present and runnable, or null otherwise. */
    static File ffmpegBinary(Context ctx) {
        if (ctx == null || ctx.getApplicationInfo() == null) return null;
        String nativeDir = ctx.getApplicationInfo().nativeLibraryDir;
        if (nativeDir == null || nativeDir.isEmpty()) return null;
        File binary = new File(nativeDir, "libffmpeg.so");
        return binary.isFile() && binary.canExecute() ? binary : null;
    }

    /** Embeds {@code cover} directly into {@code track.uri()}. Must be called off the UI thread. */
    static Outcome embed(Context ctx, Track track, Library.Source before, Artwork.Cover cover, boolean allowConsentPrompt) {
        return embed(ctx, track, before, cover, allowConsentPrompt, ffmpegBinary(ctx));
    }

    static Outcome embed(Context ctx, Track track, Library.Source before, Artwork.Cover cover,
                         boolean allowConsentPrompt, File ffmpeg) {
        return embed(ctx, track, before, cover, allowConsentPrompt, ffmpeg, PlaybackFiles.LIVE);
    }

    static Outcome embed(Context ctx, Track track, Library.Source before, Artwork.Cover cover,
                         boolean allowConsentPrompt, File ffmpeg, PlaybackFiles playback) {
        List<String> log = new ArrayList<>();
        if (ctx == null || track == null || track.uri() == null) {
            log.add("Missing track or URI.");
            return new Outcome(Status.FAILED, "Cannot embed cover: missing track.", null, before, before, log);
        }
        Library.Source prior = before != null ? before : Library.defaultSource(track);
        if (cover == null || cover.jpeg() == null || cover.jpeg().length == 0
                || cover.width() <= 0 || cover.height() <= 0) {
            log.add("Cover image data is empty or invalid.");
            return new Outcome(Status.FAILED, "Cannot embed an empty cover image.", null, prior, prior, log);
        }

        Context app = ctx.getApplicationContext();
        ContentResolver resolver = app.getContentResolver();
        Uri uri = track.uri();
        File root = new File(app.getNoBackupFilesDir(), "cover-edit");
        File work = null;
        try {
            Files.createDirectories(root.toPath());
            work = Files.createTempDirectory(root.toPath(), "edit-").toFile();

            // 1. Back up original bytes to no-backup storage before touching the user's file.
            File rawOrig = new File(work, "orig.bin");
            try (InputStream in = resolver.openInputStream(uri);
                 FileOutputStream out = new FileOutputStream(rawOrig)) {
                if (in == null) {
                    log.add("Could not open audio stream for reading.");
                    return new Outcome(Status.FAILED, "Could not read the audio file.", null, prior, prior, log);
                }
                copy(in, out);
                out.getFD().sync();
            } catch (SecurityException e) {
                log.add("Read permission denied: " + brief(e));
                return new Outcome(Status.FAILED, "Cannot read this audio file.", null, prior, prior, log);
            } catch (IOException e) {
                log.add("Failed to read original audio: " + brief(e));
                return new Outcome(Status.FAILED, "Could not read the audio file.", null, prior, prior, log);
            }

            if (rawOrig.length() == 0) {
                log.add("Original audio file is empty.");
                return new Outcome(Status.UNSUPPORTED, "This audio file is empty.", null, prior, prior, log);
            }

            String ext = detectExtension(resolver, uri, prior, rawOrig);
            File orig = ext.isEmpty() ? rawOrig : new File(work, "orig." + ext);
            if (!orig.equals(rawOrig) && !rawOrig.renameTo(orig)) orig = rawOrig;
            File next = new File(work, ext.isEmpty() ? "next.bin" : "next." + ext);
            log.add("Backed up original audio (" + orig.length() + " bytes"
                    + (ext.isEmpty() ? "" : ", " + ext) + ").");

            // 2. Primary fast lossless path: CoverTags.write + MediaMetadataRetriever verification.
            boolean ready = tryCoverTags(orig, next, cover, log);

            // 3. Fallback lossless stream-copy path: shipped libffmpeg.so + MediaMetadataRetriever verification.
            if (!ready) {
                Files.deleteIfExists(next.toPath());
                ready = tryFfmpeg(ffmpeg, work, orig, next, ext, cover, log);
            }

            if (!ready) {
                return new Outcome(Status.UNSUPPORTED,
                        "This audio file format cannot carry an embedded cover losslessly.",
                        null, prior, prior, log);
            }

            // 4. Write the verified output back to track.uri(), handling write consent and rollback on I/O error.
            if (!playback.beginWrite(uri)) return deferred(prior);
            try {
                writeBack(resolver, uri, next);
            } catch (SecurityException e) {
                return handleWriteSecurity(app, resolver, uri, prior, allowConsentPrompt, e, log);
            } catch (IOException | RuntimeException e) {
                log.add("Write failed: " + brief(e) + "; attempting restore.");
                try {
                    writeBack(resolver, uri, orig);
                    log.add("Restored original audio after write failure.");
                } catch (IOException | RuntimeException restoreFailure) {
                    log.add("Restore failed: " + brief(restoreFailure));
                    Log.w(TAG, "Could not restore original audio for " + uri, restoreFailure);
                }
                return new Outcome(Status.FAILED, "Could not save cover into the audio file.", null, prior, prior, log);
            } finally {
                playback.endWrite();
            }

            // 5. Settle MediaStore / SAF / file stamp and remove any obsolete private cover.
            Library.Source after = settle(app, resolver, uri, prior, next.length(), log);
            Artwork.forget(app, uri);
            log.add("Embedded cover (" + cover.width() + "x" + cover.height() + ", "
                    + cover.jpeg().length + " bytes).");
            return new Outcome(Status.EMBEDDED, "Cover embedded in the audio file.", null, prior, after, log);
        } catch (IOException | RuntimeException e) {
            log.add("Unexpected cover edit error: " + brief(e));
            Log.w(TAG, "Cover embed failed for " + uri, e);
            return new Outcome(Status.FAILED, "Could not embed cover: " + brief(e), null, prior, prior, log);
        } finally {
            if (work != null) {
                try { AudioDownload.clean(work.toPath()); }
                catch (IOException e) { Log.w(TAG, "Could not clean temporary cover edit directory", e); }
            }
        }
    }

    private static boolean tryCoverTags(File orig, File next, Artwork.Cover cover, List<String> log) {
        try {
            if (!CoverTags.write(orig, next, cover.jpeg(), cover.width(), cover.height())) {
                log.add("CoverTags did not support this file layout; checking FFmpeg fallback.");
                return false;
            }
        } catch (IOException | RuntimeException e) {
            log.add("CoverTags failed (" + brief(e) + "); checking FFmpeg fallback.");
            return false;
        }
        if (!verify(orig, next, cover.jpeg(), true, log, "CoverTags")) return false;
        log.add("CoverTags prepared lossless cover rewrite.");
        return true;
    }

    private static boolean tryFfmpeg(File ffmpeg, File work, File orig, File next, String ext,
                                     Artwork.Cover cover, List<String> log) {
        if (ffmpeg == null || !ffmpeg.isFile() || !ffmpeg.canExecute()) {
            log.add("FFmpeg fallback unavailable.");
            return false;
        }
        if (!isRemuxable(ext)) {
            log.add("FFmpeg fallback skipped: container '" + (ext.isEmpty() ? "unknown" : ext) + "' cannot carry embedded artwork.");
            return false;
        }
        File remuxed = new File(work, "remuxed." + ext);
        if (remuxAndTag(ffmpeg, work, orig, remuxed, next, ext, false, cover, log)) {
            log.add("FFmpeg remux + CoverTags prepared lossless cover.");
            return true;
        }
        if ("mp3".equals(ext)) {
            // CBR MP3s without a Xing frame can shift reported duration if FFmpeg writes one; retry without it.
            try { Files.deleteIfExists(remuxed.toPath()); } catch (IOException ignored) {}
            try { Files.deleteIfExists(next.toPath()); } catch (IOException ignored) {}
            if (remuxAndTag(ffmpeg, work, orig, remuxed, next, ext, true, cover, log)) {
                log.add("FFmpeg remux (no Xing) + CoverTags prepared lossless MP3 cover.");
                return true;
            }
        }
        return false;
    }

    private static boolean isRemuxable(String ext) {
        return switch (ext) {
            case "mp3", "m4a", "m4b", "alac", "flac", "ogg", "oga", "opus" -> true;
            default -> false;
        };
    }

    private static boolean remuxAndTag(File ffmpeg, File work, File orig, File remuxed, File next,
                                       String ext, boolean disableXing, Artwork.Cover cover, List<String> log) {
        if (!runFfmpegRemux(ffmpeg, work, orig, remuxed, ext, disableXing, log)) return false;
        try {
            if (!CoverTags.write(remuxed, next, cover.jpeg(), cover.width(), cover.height())) {
                log.add("CoverTags could not embed cover after FFmpeg remux.");
                return false;
            }
        } catch (IOException | RuntimeException e) {
            log.add("CoverTags failed after FFmpeg remux: " + brief(e));
            return false;
        }
        return verify(orig, next, cover.jpeg(), true, log, "FFmpeg");
    }

    /** Losslessly normalizes the audio container via shipped libffmpeg.so (-c:a copy) so CoverTags can add the cover. */
    private static boolean runFfmpegRemux(File ffmpeg, File work, File orig, File remuxed,
                                          String ext, boolean disableXing, List<String> log) {
        File outputLog = new File(work, disableXing ? "ffmpeg-noxing.log" : "ffmpeg.log");
        List<String> command = new ArrayList<>(Arrays.asList(
                ffmpeg.getAbsolutePath(), "-nostdin", "-loglevel", "error", "-y",
                "-i", orig.getAbsolutePath(),
                "-map", "0:a:0",
                "-c:a", "copy",
                "-map_metadata", "0"));
        if ("mp3".equals(ext)) {
            command.addAll(Arrays.asList("-id3v2_version", "3"));
            if (disableXing) command.addAll(Arrays.asList("-write_xing", "0"));
        }
        command.add(remuxed.getAbsolutePath());

        Process process = null;
        try {
            process = new ProcessBuilder(command)
                    .directory(work)
                    .redirectErrorStream(true)
                    .redirectOutput(outputLog)
                    .start();
            if (!process.waitFor(FFMPEG_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                log.add("FFmpeg timed out after " + FFMPEG_TIMEOUT_SECONDS + "s.");
                return false;
            }
            int exit = process.exitValue();
            if (exit != 0) {
                String detail = tail(outputLog);
                log.add("FFmpeg exited with code " + exit + (detail.isEmpty() ? "." : ": " + detail));
                return false;
            }
            if (!remuxed.isFile() || remuxed.length() == 0) {
                log.add("FFmpeg produced no output file.");
                return false;
            }
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (process != null) process.destroyForcibly();
            log.add("FFmpeg was interrupted.");
            return false;
        } catch (IOException | RuntimeException e) {
            if (process != null) process.destroyForcibly();
            log.add("FFmpeg could not run: " + brief(e));
            return false;
        }
    }

    /** Verifies duration, kept tags, and embedded artwork via MediaMetadataRetriever before writing back. */
    private static boolean verify(File orig, File next, byte[] expectedJpeg, boolean requireExactBytes,
                                  List<String> log, String stage) {
        try (MediaMetadataRetriever before = new MediaMetadataRetriever();
             MediaMetadataRetriever after = new MediaMetadataRetriever()) {
            before.setDataSource(orig.getPath());
            after.setDataSource(next.getPath());
            String duration = before.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            if (duration == null) {
                log.add(stage + " verification failed: original audio duration unreadable.");
                return false;
            }
            for (int i = 0; i < KEPT.length; i++) {
                String expected = before.extractMetadata(KEPT[i]);
                String actual = after.extractMetadata(KEPT[i]);
                if (!Objects.equals(expected, actual)) {
                    log.add(stage + " verification failed: " + KEPT_NAMES[i] + " changed.");
                    return false;
                }
            }
            byte[] embedded = after.getEmbeddedPicture();
            if (embedded == null || embedded.length == 0) {
                log.add(stage + " verification failed: no embedded cover found in output.");
                return false;
            }
            if (requireExactBytes && !Arrays.equals(expectedJpeg, embedded)) {
                log.add(stage + " verification failed: embedded cover bytes did not match.");
                return false;
            }
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(embedded, 0, embedded.length, bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                log.add(stage + " verification failed: embedded cover is unreadable.");
                return false;
            }
            return true;
        } catch (IOException | RuntimeException e) {
            log.add(stage + " verification failed: " + brief(e));
            return false;
        }
    }

    private static Outcome handleWriteSecurity(Context app, ContentResolver resolver, Uri uri,
                                               Library.Source prior, boolean allowConsentPrompt,
                                               SecurityException error, List<String> log) {
        if (MediaStore.AUTHORITY.equals(uri.getAuthority())) {
            if (!allowConsentPrompt) {
                log.add("MediaStore write permission denied.");
                return new Outcome(Status.FAILED, "Write permission was not granted for this audio file.",
                        null, prior, prior, log);
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                try {
                    PendingIntent request = MediaStore.createWriteRequest(resolver, Collections.singletonList(uri));
                    log.add("Requesting Android write permission for MediaStore item.");
                    return new Outcome(Status.NEEDS_CONSENT, "Allow akula.fm to update this audio file.",
                            request.getIntentSender(), prior, prior, log);
                } catch (RuntimeException e) {
                    log.add("Could not build Android write request: " + brief(e));
                    return new Outcome(Status.FAILED, "Android could not request write access for this file.",
                            null, prior, prior, log);
                }
            }
            if (error instanceof RecoverableSecurityException recoverable) {
                log.add("Requesting Android recoverable write permission.");
                return new Outcome(Status.NEEDS_CONSENT, "Allow akula.fm to update this audio file.",
                        recoverable.getUserAction().getActionIntent().getIntentSender(), prior, prior, log);
            }
            log.add("MediaStore write denied without recoverable intent: " + brief(error));
            return new Outcome(Status.FAILED, "Android did not allow modifying this audio file.",
                    null, prior, prior, log);
        }
        if (DocumentsContract.isDocumentUri(app, uri) || "content".equals(uri.getScheme())) {
            log.add("Folder write access denied: " + brief(error));
            return new Outcome(Status.FAILED, "Choose the folder again in Folders to grant write access.",
                    null, prior, prior, log);
        }
        log.add("Write permission denied: " + brief(error));
        return new Outcome(Status.FAILED, "Cannot write to this audio file.", null, prior, prior, log);
    }

    private static void writeBack(ContentResolver resolver, Uri uri, File source) throws IOException {
        try (InputStream in = new FileInputStream(source)) {
            ParcelFileDescriptor fd;
            try {
                fd = resolver.openFileDescriptor(uri, "wt");
            } catch (IllegalArgumentException unsupportedMode) {
                fd = resolver.openFileDescriptor(uri, "w");
            }
            if (fd == null) throw new FileNotFoundException("The audio file is unavailable.");
            try (FileOutputStream out = new ParcelFileDescriptor.AutoCloseOutputStream(fd)) {
                copy(in, out);
                out.getChannel().truncate(source.length());
                out.getFD().sync();
            }
        }
    }

    private static Library.Source settle(Context app, ContentResolver resolver, Uri uri,
                                         Library.Source prior, long expectedLength, List<String> log) {
        if (MediaStore.AUTHORITY.equals(uri.getAuthority())) {
            long deadline = SystemClock.elapsedRealtime() + SETTLE_TIMEOUT_MS;
            CancellationSignal cancel = new CancellationSignal();
            Library.Source latest = prior;
            while (true) {
                try {
                    Library.Scan scan = Library.media(resolver, uri, cancel);
                    Library.Source now = scan.tracks().isEmpty() ? null : scan.info(scan.tracks().get(0)).source();
                    if (now != null) {
                        latest = now;
                        if (now.bytes() == expectedLength && !now.equals(prior)) return now;
                    }
                } catch (RuntimeException e) {
                    log.add("MediaStore re-query error: " + brief(e));
                    return latest;
                }
                if (SystemClock.elapsedRealtime() >= deadline) {
                    log.add("MediaStore has not yet finished re-indexing the updated file.");
                    return latest;
                }
                SystemClock.sleep(200);
            }
        }
        Library.Source now = localSource(app, uri, prior, expectedLength, log);
        return now == null ? prior : now;
    }

    static boolean unchanged(Context app, Uri uri, Library.Source before) {
        if (MediaStore.AUTHORITY.equals(uri.getAuthority())) {
            Library.Scan scan = Library.media(app.getContentResolver(), uri, new CancellationSignal());
            return !scan.tracks().isEmpty() && before.equals(scan.info(scan.tracks().get(0)).source());
        }
        return before.equals(localSource(app, uri, before, before.bytes(), new ArrayList<>()));
    }

    private static Library.Source localSource(Context app, Uri uri, Library.Source prior, long expectedLength,
                                              List<String> log) {
        if (DocumentsContract.isDocumentUri(app, uri)) {
            String[] cols = {Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED};
            try (Cursor c = app.getContentResolver().query(uri, cols, null, null, null)) {
                if (c != null && c.moveToFirst()) {
                    long size = c.isNull(0) ? expectedLength : c.getLong(0);
                    long millis = c.isNull(1) ? -1 : c.getLong(1);
                    return new Library.Source(prior.key(), size, millis > 0 ? millis / 1000 : -1, Long.toString(millis));
                }
            } catch (RuntimeException e) {
                log.add("Folder document re-query failed: " + brief(e));
            }
            return null;
        }
        if ("file".equalsIgnoreCase(uri.getScheme()) && uri.getPath() != null) {
            File file = new File(uri.getPath());
            long millis = file.lastModified();
            return new Library.Source(prior.key(), file.length(), millis > 0 ? millis / 1000 : -1, Long.toString(millis));
        }
        return null;
    }

    private static String detectExtension(ContentResolver resolver, Uri uri, Library.Source prior, File orig) {
        String ext = extensionFromName(displayName(resolver, uri));
        if (!ext.isEmpty()) return ext;
        ext = extensionFromName(uri.getLastPathSegment());
        if (!ext.isEmpty()) return ext;
        ext = extensionFromName(prior == null ? null : prior.key());
        if (!ext.isEmpty()) return ext;
        String mime = null;
        try { mime = resolver.getType(uri); } catch (RuntimeException ignored) {}
        if (mime != null) {
            ext = switch (mime.toLowerCase(Locale.ROOT)) {
                case "audio/mpeg", "audio/mp3" -> "mp3";
                case "audio/mp4", "audio/x-m4a", "audio/m4a" -> "m4a";
                case "audio/flac", "audio/x-flac" -> "flac";
                case "audio/opus" -> "opus";
                case "audio/ogg", "application/ogg" -> sniffOggExtension(orig);
                case "audio/wav", "audio/x-wav" -> "wav";
                case "audio/aac", "audio/aacp" -> "aac";
                default -> "";
            };
            if (!ext.isEmpty()) return ext;
        }
        return sniffMagic(orig);
    }

    private static String displayName(ContentResolver resolver, Uri uri) {
        if (!"content".equals(uri.getScheme())) return null;
        try (Cursor c = resolver.query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && !c.isNull(0)) return c.getString(0);
        } catch (RuntimeException ignored) {}
        return null;
    }

    private static String extensionFromName(String name) {
        if (name == null || name.isEmpty()) return "";
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf(':'));
        String base = slash >= 0 ? name.substring(slash + 1) : name;
        int dot = base.lastIndexOf('.');
        if (dot < 0 || dot >= base.length() - 1) return "";
        String ext = base.substring(dot + 1).toLowerCase(Locale.ROOT);
        return KNOWN_EXT.contains(ext) ? ext : "";
    }

    private static String sniffOggExtension(File file) {
        byte[] head = readHead(file, 64);
        String ascii = new String(head, StandardCharsets.ISO_8859_1);
        return ascii.contains("OpusHead") ? "opus" : "ogg";
    }

    private static String sniffMagic(File file) {
        byte[] head = readHead(file, 64);
        if (head.length < 4) return "";
        if (startsWith(head, 0, "ID3")) return "mp3";
        if (startsWith(head, 0, "fLaC")) return "flac";
        if (startsWith(head, 0, "OggS")) {
            return new String(head, StandardCharsets.ISO_8859_1).contains("OpusHead") ? "opus" : "ogg";
        }
        if (head.length >= 8 && startsWith(head, 4, "ftyp")) return "m4a";
        if (head.length >= 12 && startsWith(head, 0, "RIFF") && startsWith(head, 8, "WAVE")) return "wav";
        int sync = ((head[0] & 0xff) << 8) | (head[1] & 0xff);
        if ((sync & 0xffe0) == 0xffe0 && (sync & 0x18) != 0x08 && (sync & 0x06) != 0) return "mp3";
        return "";
    }

    private static byte[] readHead(File file, int limit) {
        int size = (int) Math.min(limit, file.length());
        if (size <= 0) return new byte[0];
        byte[] bytes = new byte[size];
        try (InputStream in = new FileInputStream(file)) {
            int read = 0;
            while (read < size) {
                int n = in.read(bytes, read, size - read);
                if (n < 0) break;
                read += n;
            }
            return read == size ? bytes : Arrays.copyOf(bytes, read);
        } catch (IOException e) {
            return new byte[0];
        }
    }

    private static boolean startsWith(byte[] data, int offset, String ascii) {
        if (offset < 0 || offset + ascii.length() > data.length) return false;
        for (int i = 0; i < ascii.length(); i++) {
            if (data[offset + i] != (byte) ascii.charAt(i)) return false;
        }
        return true;
    }

    private static String tail(File file) {
        if (!file.isFile() || file.length() == 0) return "";
        try (RandomAccessFile in = new RandomAccessFile(file, "r")) {
            int size = (int) Math.min(in.length(), 1024);
            byte[] bytes = new byte[size];
            in.seek(in.length() - size);
            in.readFully(bytes);
            String text = new String(bytes, StandardCharsets.UTF_8).trim();
            int newline = text.lastIndexOf('\n');
            return newline >= 0 ? text.substring(newline + 1).trim() : text;
        } catch (IOException e) {
            return "";
        }
    }

    private static String brief(Throwable t) {
        String msg = t == null ? "" : t.getMessage();
        if (msg == null || msg.trim().isEmpty()) return t == null ? "unknown error" : t.getClass().getSimpleName();
        return msg.trim().replace('\n', ' ');
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buffer = new byte[BUFFER];
        for (int n; (n = in.read(buffer)) != -1; ) out.write(buffer, 0, n);
    }
}
