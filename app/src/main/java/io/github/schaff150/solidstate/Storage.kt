package io.github.schaff150.solidstate

import org.json.JSONObject
import java.io.File

/**
 * What SolidState keeps in the TV's cache, and how much of it: sleeve pictures (ImageCache) and songs
 * the music server converted (Library.converted). Settings > Storage picks half, the usual or double
 * of both caps, and can empty both; either is fetched again when a record wants it. Album look-ups
 * (sides, facts) are small and kept apart for good, so nothing here touches them.
 */
class Storage(
    private val settings: SettingsStore,
    private val images: ImageCache,
    private val convertedDir: File,
    private val version: String,
    private val picturesBase: Long = ImageCache.CAP_BYTES,
    private val convertedBase: Long = Library.CONVERTED_CAP_BYTES,
) {
    /** small, normal or large. */
    val size: String get() = settings.get(KEY)?.takeIf { it in SIZES } ?: "normal"

    fun picturesCap(): Long = scaled(picturesBase)
    fun convertedCap(): Long = scaled(convertedBase)
    private fun scaled(b: Long) = when (size) { "small" -> b / 2; "large" -> b * 2; else -> b }

    // The choice made last time holds from the start, so a smaller cap chosen then is kept to now.
    init { keepTo() }

    /** A new size: kept, and both caches brought under it at once. False for a size that does not exist. */
    fun choose(s: String): Boolean {
        if (s !in SIZES) return false
        settings.put(KEY, s)
        keepTo()
        return true
    }

    private fun keepTo() {
        images.resize(picturesCap())
        Library.trimConverted(convertedDir, convertedCap(), keep = null)
    }

    fun clear() { images.clear(); Library.clearConverted(convertedDir) }

    /** What Settings shows: the version, both caches as used and cap in bytes, and the size chosen. */
    fun state(): JSONObject = JSONObject()
        .put("version", version).put("size", size)
        .put("pictures", JSONObject().put("used", images.usedBytes()).put("cap", picturesCap()))
        .put("converted", JSONObject().put("used", Library.convertedBytes(convertedDir)).put("cap", convertedCap()))

    companion object {
        const val KEY = "storage.size"
        val SIZES = setOf("small", "normal", "large")
    }
}
