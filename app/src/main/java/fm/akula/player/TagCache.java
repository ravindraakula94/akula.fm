package fm.akula.player;

import android.util.AtomicFile;
import android.util.Log;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * Tags read from inside audio files. Opening a file takes far longer than listing it, so each version of a file is
 * opened once and its tags are kept for later launches.
 */
class TagCache {
    private final Map<Library.Source, Library.Tags> known = new HashMap<>();
    private AtomicFile file;
    private boolean changed;

    /** Adds the tags saved by earlier launches. Only the first call reads them. */
    synchronized void open(File path) {
        if (file != null) return;
        file = new AtomicFile(path);
        // Binary because every launch reads it. Parsing the same data as JSON took four times as long.
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(file.openRead()))) {
            for (int n = in.readInt(); n > 0; n--)
                known.put(new Library.Source(in.readUTF(), in.readLong(), in.readLong(), in.readUTF()),
                        new Library.Tags(in.readUTF(), in.readUTF(), in.readUTF(), in.readUTF(), in.readBoolean(), in.readLong()));
        } catch (FileNotFoundException e) {
            // The first launch, or Android cleared the cache.
        } catch (IOException e) {
            Log.w("AkulaLibrary", "Couldn't read saved tags; opening the files again", e);
        }
    }

    synchronized Library.Tags get(Library.Source source) { return known.get(source); }

    synchronized void put(Library.Source source, Library.Tags tags) {
        // writeUTF can't hold very long text, and one odd file mustn't stop the others from being saved.
        if (tags.toString().length() > 20_000) return;
        known.put(source, tags);
        changed = true;
    }

    /** Forgets files that are gone and earlier versions of changed ones. */
    synchronized void retain(Set<Library.Source> live) {
        if (known.keySet().retainAll(live)) changed = true;
    }

    synchronized void save() {
        if (!changed || file == null) return;
        FileOutputStream out = null;
        try {
            out = file.startWrite();
            DataOutputStream data = new DataOutputStream(new BufferedOutputStream(out));
            data.writeInt(known.size());
            for (Map.Entry<Library.Source, Library.Tags> entry : known.entrySet()) {
                Library.Source source = entry.getKey();
                data.writeUTF(source.key());
                data.writeLong(source.bytes());
                data.writeLong(source.modifiedSeconds());
                data.writeUTF(source.revision());
                Library.Tags tags = entry.getValue();
                data.writeUTF(tags.title());
                data.writeUTF(tags.artist());
                data.writeUTF(tags.album());
                data.writeUTF(tags.albumArtist());
                data.writeBoolean(tags.compilation());
                data.writeLong(tags.duration());
            }
            data.flush();
            file.finishWrite(out);
            changed = false;
        } catch (IOException e) {
            file.failWrite(out);
            Log.w("AkulaLibrary", "Couldn't save tags; the next launch opens the files again", e);
        }
    }
}
