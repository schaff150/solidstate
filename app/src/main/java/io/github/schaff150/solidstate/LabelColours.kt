package io.github.schaff150.solidstate

import org.json.JSONObject
import kotlin.math.pow

/**
 * The colour of the paper label in the middle of the record. A well-known record company gets the
 * colour its labels are remembered for; any other gets the main colour of the album's cover. The
 * deck page draws the label itself and prints on it in the ink chosen here.
 */
object LabelColours {
    /**
     * Record companies and the label colour most people would picture. Many changed their labels
     * over the years; this is one representative colour each, not a history. Keys are the name
     * boiled down by `key()`; a longer name that starts with a key matches it too.
     */
    private val TABLE = mapOf(
        "columbia" to "#c1272d", "cbs" to "#e2661d", "epic" to "#ef8a1d", "portrait" to "#8e9aa3",
        "capitol" to "#e8721c", "apple" to "#7fa33a", "parlophone" to "#1b1b1b", "emi" to "#b8312f", "harvest" to "#c9cf3a",
        "atlantic" to "#d2452a", "atco" to "#f0cf2b", "elektra" to "#c47a3a", "asylum" to "#7fb0d4", "nonesuch" to "#d9d2c0",
        "warnerbros" to "#6f8f3a", "warner" to "#6f8f3a", "reprise" to "#c9a878", "sire" to "#f0c12c", "geffen" to "#dfe3e6",
        "swansong" to "#d8cdb0", "rollingstones" to "#f3d020", "bearsville" to "#7a5a3a", "capricorn" to "#c8b28c",
        "motown" to "#1f4e9c", "tamla" to "#f0c419", "gordy" to "#5b2a86", "stax" to "#f2c200", "volt" to "#c1272d",
        "philadelphiainternational" to "#3a8a5c", "chess" to "#1f4fa3", "sun" to "#f6d21c", "specialty" to "#f4d01c",
        "bluenote" to "#1f5fae", "verve" to "#1a1a1a", "impulse" to "#f26a1b", "prestige" to "#f2d02a", "riverside" to "#2a4f9c",
        "ecm" to "#e6e3dc", "savoy" to "#7a1f2b",
        "rca" to "#f26b1d", "rcavictor" to "#f26b1d", "mca" to "#1a1a1a", "decca" to "#1d3f8f", "london" to "#24408e",
        "deram" to "#6b4a2b", "threshold" to "#27408b", "mercury" to "#c11f2d", "philips" to "#1b2a5c", "polydor" to "#d2232a",
        "vertigo" to "#141414", "deutschegrammophon" to "#f6c700", "fontana" to "#2b2b2b",
        "island" to "#e8558f", "chrysalis" to "#3f7d46", "charisma" to "#e67aa5", "virgin" to "#b8322a", "immediate" to "#b79ad6",
        "purple" to "#5c2d91", "stiff" to "#1a1a1a", "2tone" to "#161616", "roughtrade" to "#1a1a1a", "factory" to "#e8e4da",
        "am" to "#c8a26b", "arista" to "#4a79b8", "casablanca" to "#c9a05a", "fantasy" to "#22306b", "unitedartists" to "#e08a2c",
        "liberty" to "#1b3f7a", "imperial" to "#1a1a1a", "dunhill" to "#1a1a1a", "abc" to "#1a1a1a", "buddah" to "#7b2d4f",
        "monument" to "#5a3a2a", "roulette" to "#e98b2a", "veejay" to "#161616", "king" to "#1e3f8a",
        "subpop" to "#161616", "dgc" to "#dfe3e6", "sst" to "#161616", "defjam" to "#161616", "sugarhill" to "#3f6fb5",
        "tommyboy" to "#e7e2d6", "windhamhill" to "#e9e6df", "telarc" to "#b8322a",
    )
    private val KEYS_BY_LENGTH = TABLE.keys.filter { it.length >= 5 }.sortedByDescending { it.length }
    private val FILLER = Regex("\\b(records?|recordings?|recording company|music|inc|ltd|llc|corp|corporation|company|co|the|label|group)\\b")

    /** "Warner Bros. Records Inc." -> "warnerbros", "A&M Records" -> "am". */
    fun key(name: String): String =
        FILLER.replace(name.lowercase().replace("&", " "), " ").replace(Regex("[^a-z0-9]+"), "")

    /** The colour for a record company, or null when it is not in the table. */
    fun forLabel(name: String?): JSONObject? {
        val k = key(name ?: "").ifEmpty { return null }
        val bg = TABLE[k] ?: KEYS_BY_LENGTH.firstOrNull { k.startsWith(it) }?.let { TABLE[it] } ?: return null
        return colour(bg)
    }

    /** A background with the ink that reads best on it. */
    fun colour(bg: String): JSONObject = JSONObject().put("bg", bg).put("ink", ink(bg))

    /** Dark or light ink, whichever stands out more from the paper (WCAG contrast). */
    fun ink(bg: String): String {
        val paper = luminance(bg)
        val dark = luminance("#1a1a1a")
        val light = luminance("#ece8e0")
        return if ((paper + .05) / (dark + .05) >= (light + .05) / (paper + .05)) "#1a1a1a" else "#ece8e0"
    }

    private fun luminance(hex: String): Double {
        val n = hex.removePrefix("#").toInt(16)
        fun ch(v: Int): Double { val c = v / 255.0; return if (c <= .03928) c / 12.92 else ((c + .055) / 1.055).pow(2.4) }
        return .2126 * ch(n shr 16 and 255) + .7152 * ch(n shr 8 and 255) + .0722 * ch(n and 255)
    }

    /**
     * The main colour of a picture, as label paper: the colour most of its coloured area shares,
     * kept away from near-white and near-black so the print on the label stays readable. Null for
     * a picture with no pixels. A black-and-white cover gives a dark grey.
     */
    fun fromPixels(px: IntArray): String? {
        if (px.isEmpty()) return null
        val weight = DoubleArray(4096)
        val sum = Array(4096) { DoubleArray(3) }
        var gr = 0.0; var gg = 0.0; var gb = 0.0
        for (p in px) {
            val r = p shr 16 and 255; val g = p shr 8 and 255; val b = p and 255
            gr += r; gg += g; gb += b
            val max = maxOf(r, g, b); val min = minOf(r, g, b)
            val sat = if (max == 0) 0.0 else (max - min) / max.toDouble()
            val v = max / 255.0
            if (sat < .18 || v < .16) continue                    // greys, white and black say nothing about the colour
            val w = sat * (0.4 + v)                               // strong, bright colour counts for more
            val k = (r shr 4 shl 8) or (g shr 4 shl 4) or (b shr 4)
            weight[k] += w
            sum[k][0] += r * w; sum[k][1] += g * w; sum[k][2] += b * w
        }
        val best = weight.indices.maxByOrNull { weight[it] }!!
        val rgb = if (weight[best] >= px.size * 0.004) sum[best].map { it / weight[best] }
        else listOf(gr / px.size, gg / px.size, gb / px.size).map { it * 0.3 + 28 }     // no colour to speak of: charcoal
        return paper(rgb[0], rgb[1], rgb[2])
    }

    /** Hold a colour's lightness between a deep ink and a light paper, keeping its hue. */
    private fun paper(r: Double, g: Double, b: Double): String {
        val max = maxOf(r, g, b); val min = minOf(r, g, b)
        val l = (max + min) / 510.0
        val target = l.coerceIn(0.2, 0.6)
        // move every channel towards black or white by the same share
        fun fix(c: Double): Int {
            val v = if (target < l) c * (target / l) else if (l < target && l < 1) 255 - (255 - c) * ((1 - target) / (1 - l)) else c
            return v.toInt().coerceIn(0, 255)
        }
        return "#%02x%02x%02x".format(fix(r), fix(g), fix(b))
    }
}
