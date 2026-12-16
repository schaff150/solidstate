package io.github.schaff150.solidstate

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** The album list as a SQLite file in the app's own storage on the TV. */
class SqliteCatalogue(context: Context) : SQLiteOpenHelper(context, "catalogue.db", null, 3), CatalogueStore {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE albums(id TEXT PRIMARY KEY, title TEXT NOT NULL, artist TEXT NOT NULL, year INTEGER, " +
                "cover INTEGER NOT NULL, mb_album TEXT, mb_group TEXT, cover_id TEXT, cover_v TEXT, sortkey TEXT NOT NULL, seen INTEGER NOT NULL)"
        )
        db.execSQL("CREATE INDEX albums_sort ON albums(sortkey)")
        db.execSQL("CREATE TABLE meta(k TEXT PRIMARY KEY, v TEXT NOT NULL)")
    }

    // The list is only a copy of what the music server holds: a new layout starts it again.
    override fun onUpgrade(db: SQLiteDatabase, from: Int, to: Int) {
        db.execSQL("DROP TABLE IF EXISTS albums")
        db.execSQL("DROP TABLE IF EXISTS meta")
        onCreate(db)
    }

    private fun album(c: Cursor) = Album(
        id = c.getString(0), title = c.getString(1), artist = c.getString(2),
        year = if (c.isNull(3)) null else c.getInt(3), hasCover = c.getInt(4) != 0,
        mbAlbum = if (c.isNull(5)) null else c.getString(5), mbGroup = if (c.isNull(6)) null else c.getString(6),
        coverId = if (c.isNull(7)) null else c.getString(7),
        coverVersion = if (c.isNull(8)) null else c.getString(8),
    )

    private fun list(where: String?, args: Array<String>?): List<Album> {
        val out = ArrayList<Album>()
        readableDatabase.query("albums", COLS, where, args, null, null, "sortkey").use { c -> while (c.moveToNext()) out.add(album(c)) }
        return out
    }

    override fun count(): Int =
        readableDatabase.rawQuery("SELECT COUNT(*) FROM albums", null).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }

    override fun all(): List<Album> = list(null, null)

    override fun search(text: String): List<Album> {
        val words = searchWords(text)
        if (words.isEmpty()) return all()
        val where = words.joinToString(" AND ") { "(artist LIKE ? ESCAPE '\\' OR title LIKE ? ESCAPE '\\')" }
        val args = words.flatMap { w -> val p = "%" + w.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"; listOf(p, p) }
        return list(where, args.toTypedArray())
    }

    override fun get(id: String): Album? = list("id = ?", arrayOf(id)).firstOrNull()

    override fun put(albums: List<Album>, stamp: Long) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val st = db.compileStatement("INSERT OR REPLACE INTO albums(id,title,artist,year,cover,mb_album,mb_group,cover_id,cover_v,sortkey,seen) VALUES(?,?,?,?,?,?,?,?,?,?,?)")
            for (a in albums) {
                st.clearBindings()
                st.bindString(1, a.id)
                st.bindString(2, a.title)
                st.bindString(3, a.artist)
                if (a.year != null) st.bindLong(4, a.year.toLong()) else st.bindNull(4)
                st.bindLong(5, if (a.hasCover) 1 else 0)
                if (a.mbAlbum != null) st.bindString(6, a.mbAlbum) else st.bindNull(6)
                if (a.mbGroup != null) st.bindString(7, a.mbGroup) else st.bindNull(7)
                if (a.coverId != null) st.bindString(8, a.coverId) else st.bindNull(8)
                if (a.coverVersion != null) st.bindString(9, a.coverVersion) else st.bindNull(9)
                st.bindString(10, a.sortKey)
                st.bindLong(11, stamp)
                st.executeInsert()
            }
            st.close()
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    override fun dropOlderThan(stamp: Long): Int = writableDatabase.delete("albums", "seen < ?", arrayOf(stamp.toString()))

    override fun clear() {
        writableDatabase.delete("albums", null, null)
        writableDatabase.delete("meta", null, null)
    }

    override fun meta(key: String): String? =
        readableDatabase.rawQuery("SELECT v FROM meta WHERE k = ?", arrayOf(key)).use { c -> if (c.moveToFirst()) c.getString(0) else null }

    override fun setMeta(key: String, value: String) {
        writableDatabase.execSQL("INSERT OR REPLACE INTO meta(k, v) VALUES(?, ?)", arrayOf(key, value))
    }

    private companion object {
        val COLS = arrayOf("id", "title", "artist", "year", "cover", "mb_album", "mb_group", "cover_id", "cover_v")
    }
}
