package io.github.schaff150.solidstate

/**
 * Which song files the deck page (the TV's WebView) can play as they are, and what to ask the
 * music server for when it cannot: ALAC, DSD, WMA, APE and the like, and rates above 192 kHz.
 */
object Formats {
    /**
     * The page plays a file up to this rate as it is. The WebView brings every rate down to the TV's
     * own (48 kHz on the Streamer) whatever it is given, so a server conversion on the way gains nothing.
     */
    const val PLAY_MAX_RATE = 192_000

    /** A song the server converts anyway comes back no higher than this: smaller, and sooner ready. */
    const val MAX_RATE = 96_000

    /** Test builds only: convert every song, to try the conversion path with an ordinary library. */
    @Volatile var convertEverything = false

    private val PLAYS = setOf("mp3", "aac", "flac", "opus", "vorbis")
    private val ODD_BOXES = listOf("matroska", "mka", "asf", "wma", "ape", "wv", "aiff", "dsf", "dff")

    fun pagePlays(song: Song): Boolean {
        if (convertEverything) return false
        if (song.sampleRate > PLAY_MAX_RATE) return false
        val codec = song.codec.lowercase()
        val box = song.container.lowercase()
        if (ODD_BOXES.any { box.contains(it) }) return false
        if (codec.isEmpty()) return true                       // the server did not say: try the file as it is
        if (codec in PLAYS) return true
        return codec.startsWith("pcm_") && box.contains("wav") // plain WAV
    }

    /** The sample rate to ask for when converting, or null to keep the file's own. */
    fun convertRate(song: Song): Int? = when {
        song.sampleRate in 1..MAX_RATE -> null
        song.sampleRate > MAX_RATE && song.sampleRate % 44_100 == 0 -> 88_200   // DSD and the 44.1 family
        song.sampleRate > MAX_RATE -> 96_000
        else -> null
    }

    /** Bits per sample to ask for: CD quality unless the file holds more. */
    fun convertBits(song: Song): Int = if (song.bitDepth > 16 || song.codec.lowercase().startsWith("dsd")) 24 else 16
}

/** One fix for FLAC files that were written as a stream. */
object Flac {
    /**
     * A FLAC the music server converts on the fly says "length unknown" in its header, so a player
     * cannot show how long the song is or seek well. The length is known from the library: write it in.
     * Leaves the file alone when it is not such a FLAC or already has a length.
     */
    fun writeLength(file: java.io.File, seconds: Double) {
        if (seconds <= 0) return
        try {
            java.io.RandomAccessFile(file, "rw").use { f ->
                val head = ByteArray(26)
                if (f.length() < head.size) return
                f.readFully(head)
                // "fLaC", then the first block, which must be STREAMINFO (type 0, 34 bytes).
                if (head[0] != 'f'.code.toByte() || head[1] != 'L'.code.toByte() || head[2] != 'a'.code.toByte() || head[3] != 'C'.code.toByte()) return
                if ((head[4].toInt() and 0x7f) != 0) return
                // Bytes 18..25: sample rate (20 bits), channels (3), bits per sample (5), samples in total (36).
                var v = 0L
                for (i in 18..25) v = (v shl 8) or (head[i].toLong() and 0xff)
                val rate = v ushr 44
                val total = v and 0xFFFFFFFFFL
                if (rate <= 0 || total != 0L) return
                val samples = Math.round(seconds * rate) and 0xFFFFFFFFFL
                val out = (v and 0xFFFFFFFFFL.inv()) or samples
                f.seek(18)
                f.write(ByteArray(8) { i -> (out ushr (8 * (7 - i))).toByte() })
            }
        } catch (e: java.io.IOException) {
            // The file still plays without it.
        }
    }
}
