package io.github.schaff150.solidstate

/**
 * The oldest WebView (Chrome) the deck page works in. The page's newest needs, each from Chrome 88:
 * the :is() selector (each deck's styles hang off it, so without it the decks come apart), the
 * aspect-ratio and inset properties in the stylesheets; and from older versions, the ||= operator
 * (85), ?? (80), Element.animate().finished (84) and flex-box gap (84). The :has() selector (105) is
 * also used, for a light shine on coloured vinyl only, and its absence costs nothing else.
 * index.html and setup.html check the same floor in the page itself (their first script).
 */
object WebViewFloor {
    const val CHROME = 88

    /** The major version in a WebView's version name ("158.0.8127.92" is 158), or null when it does not say. */
    fun major(versionName: String?): Int? =
        Regex("^\\s*(\\d{2,4})\\.").find(versionName ?: "")?.groupValues?.get(1)?.toIntOrNull()

    /** True only when the version is known and below the floor: an unknown one is given the benefit of the doubt. */
    fun tooOld(versionName: String?): Boolean = major(versionName)?.let { it < CHROME } ?: false
}
