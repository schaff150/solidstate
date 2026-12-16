package io.github.schaff150.solidstate

/**
 * The album list kept on the TV, so the shelf opens at once and without the music server.
 * On the TV it is a SQLite file (SqliteCatalogue); tests and the desktop dev service keep it in memory.
 */
interface CatalogueStore {
    fun count(): Int

    /** Every album in shelf order. */
    fun all(): List<Album>

    /** Albums whose artist or title holds every word of the text. */
    fun search(text: String): List<Album>

    fun get(id: String): Album?

    /** Add or replace albums, marking them as seen in the refresh with this stamp. */
    fun put(albums: List<Album>, stamp: Long)

    /** After a complete refresh: forget albums the server no longer has. Returns how many went. */
    fun dropOlderThan(stamp: Long): Int

    /** Forget everything, notes included (a different server or user). */
    fun clear()

    /** Small notes kept with the list: when it was last refreshed and which server it came from. */
    fun meta(key: String): String?
    fun setMeta(key: String, value: String)
}

/** Search words as the shelf page cuts them: lower case, letters and digits only. */
internal fun searchWords(text: String): List<String> =
    text.lowercase().replace(Regex("[^\\p{L}\\p{Nd} ]+"), " ").split(' ').filter { it.isNotEmpty() }

class MemoryCatalogue : CatalogueStore {
    private val albums = HashMap<String, Pair<Album, Long>>()
    private val notes = HashMap<String, String>()

    @Synchronized override fun count() = albums.size
    @Synchronized override fun all() = albums.values.map { it.first }.sortedBy { it.sortKey }
    @Synchronized override fun search(text: String): List<Album> {
        val words = searchWords(text)
        return all().filter { a -> val hay = (a.artist + " " + a.title).lowercase(); words.all { hay.contains(it) } }
    }
    @Synchronized override fun get(id: String) = albums[id]?.first
    @Synchronized override fun put(albums: List<Album>, stamp: Long) { for (a in albums) this.albums[a.id] = a to stamp }
    @Synchronized override fun dropOlderThan(stamp: Long): Int {
        val old = albums.filterValues { it.second < stamp }.keys
        old.forEach { albums.remove(it) }
        return old.size
    }
    @Synchronized override fun clear() { albums.clear(); notes.clear() }
    @Synchronized override fun meta(key: String) = notes[key]
    @Synchronized override fun setMeta(key: String, value: String) { notes[key] = value }
}
