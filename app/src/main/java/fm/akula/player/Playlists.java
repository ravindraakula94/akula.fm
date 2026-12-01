package fm.akula.player;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import java.util.ArrayList;
import java.util.List;

final class Playlists extends SQLiteOpenHelper {
    record Entry(long id, String name, int count) {}

    Playlists(Context context) { this(context, "playlists.db"); }
    Playlists(Context context, String database) { super(context, database, null, 1); }

    @Override public void onConfigure(SQLiteDatabase db) { db.setForeignKeyConstraintsEnabled(true); }
    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE lists (id INTEGER PRIMARY KEY, name TEXT NOT NULL COLLATE NOCASE UNIQUE)");
        db.execSQL("CREATE TABLE songs (list_id INTEGER NOT NULL REFERENCES lists(id) ON DELETE CASCADE,"
                + " uri TEXT NOT NULL, position INTEGER NOT NULL, PRIMARY KEY(list_id,uri))");
        db.execSQL("CREATE INDEX songs_order ON songs(list_id,position)");
    }
    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        throw new IllegalStateException("Unexpected playlist database version: " + oldVersion + " -> " + newVersion);
    }
    List<Entry> all() {
        List<Entry> result = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery("SELECT l.id,l.name,COUNT(s.uri) FROM lists l "
                + "LEFT JOIN songs s ON s.list_id=l.id GROUP BY l.id ORDER BY l.name COLLATE NOCASE", null)) {
            while (c.moveToNext()) result.add(new Entry(c.getLong(0), c.getString(1), c.getInt(2)));
        }
        return result;
    }
    long create(String name) {
        String trimmed = name.trim();
        if (trimmed.isEmpty()) throw new IllegalArgumentException("Enter a playlist name.");
        ContentValues values = new ContentValues();
        values.put("name", trimmed);
        return getWritableDatabase().insertOrThrow("lists", null, values);
    }
    void delete(long id) {
        getWritableDatabase().delete("lists", "id=?", new String[]{Long.toString(id)});
    }
    List<String> songs(long id) {
        List<String> result = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery("SELECT uri FROM songs WHERE list_id=? ORDER BY position",
                new String[]{Long.toString(id)})) {
            while (c.moveToNext()) result.add(c.getString(0));
        }
        return result;
    }
    void add(long id, String uri) {
        getWritableDatabase().execSQL("INSERT INTO songs(list_id,uri,position) "
                + "SELECT ?,?,COALESCE(MAX(position),-1)+1 FROM songs WHERE list_id=?", new Object[]{id,uri,id});
    }
    void remove(long id, String uri) {
        getWritableDatabase().delete("songs", "list_id=? AND uri=?", new String[]{Long.toString(id),uri});
    }
    /** Drops every row for these URIs from all playlists, e.g. a deleted song and the folder URIs that alias it. */
    void removeEverywhere(List<String> uris) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            for (String uri : uris) db.delete("songs", "uri=?", new String[]{uri});
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
    }
    void move(long id, String uri, int delta) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            List<String> order = songs(id);
            int from = order.indexOf(uri), to = from + delta;
            if (from >= 0 && to >= 0 && to < order.size()) {
                java.util.Collections.swap(order, from, to);
                for (int i = 0; i < order.size(); i++) {
                    db.execSQL("UPDATE songs SET position=? WHERE list_id=? AND uri=?", new Object[]{i,id,order.get(i)});
                }
            }
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
    }
}
