package io.github.schaff150.solidstate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmallThingsTest {
    @Test fun theAboutScreenShowsThePrivacyPolicysAddress() {
        val page = java.io.File("src/main/assets/web/index.html").readText()
        assertTrue(PRIVACY_POLICY.removePrefix("https://") in page)
    }

    @Test fun typedAddressesBecomeAddressesToTry() {
        assertEquals(listOf("http://192.168.1.10:8096", "http://192.168.1.10:4533", "https://192.168.1.10", "http://192.168.1.10"), Address.candidates(" 192.168.1.10 "))
        assertEquals(listOf("http://music.lan:8096", "https://music.lan:8096"), Address.candidates("music.lan:8096"))
        assertEquals(listOf("https://jf.example.org/music"), Address.candidates("https://jf.example.org/music/"))
        assertEquals(listOf("http://nas", "http://nas:8096", "http://nas:4533"), Address.candidates("HTTP://nas"))
        assertEquals(listOf("http://nas:8096/jellyfin", "http://nas:4533/jellyfin", "https://nas/jellyfin", "http://nas/jellyfin"), Address.candidates("nas/jellyfin"))
        assertEquals(listOf("http://music.lan:4533", "https://music.lan:4533"), Address.candidates("music.lan:4533"))
        assertEquals(listOf("http://10.0.0.5:4533"), Address.candidates("http://10.0.0.5:4533"))
        assertEquals(emptyList<String>(), Address.candidates("  "))
        assertEquals(emptyList<String>(), Address.candidates("my server"))
    }

    private fun song(codec: String, box: String, rate: Int = 44100, bits: Int = 16) =
        Song("1", "t", 200.0, 1, 1, emptyList(), codec, box, rate, bits)

    @Test fun whatThePagePlaysAndWhatTheServerConverts() {
        for ((codec, box) in listOf("flac" to "flac", "mp3" to "mp3", "aac" to "m4a", "opus" to "ogg", "vorbis" to "ogg", "pcm_s16le" to "wav", "" to ""))
            assertTrue("$codec in $box", Formats.pagePlays(song(codec, box)))
        for ((codec, box) in listOf("alac" to "m4a", "dsd_lsbf_planar" to "dsf", "wmav2" to "asf", "ape" to "ape", "pcm_s16be" to "aiff", "wavpack" to "wv"))
            assertFalse("$codec in $box", Formats.pagePlays(song(codec, box)))
        assertTrue(Formats.pagePlays(song("flac", "flac", 96000, 24)))
        assertTrue("a high-rate FLAC plays as it is", Formats.pagePlays(song("flac", "flac", 192000, 24)))
        assertFalse(Formats.pagePlays(song("flac", "flac", 352800, 24)))
        assertEquals(96000, Formats.convertRate(song("alac", "m4a", 192000, 24)))
        assertEquals(88200, Formats.convertRate(song("flac", "flac", 352800, 24)))
        assertEquals(88200, Formats.convertRate(song("dsd_lsbf_planar", "dsf", 2822400, 1)))
        assertNull(Formats.convertRate(song("alac", "m4a")))
        assertEquals(16, Formats.convertBits(song("alac", "m4a")))
        assertEquals(24, Formats.convertBits(song("flac", "flac", 192000, 24)))
        assertEquals(24, Formats.convertBits(song("dsd_lsbf_planar", "dsf", 2822400, 1)))
    }

    @Test fun byteRangesForSeekingInAKeptFile() {
        assertEquals(0L to 99L, LocalServer.byteRange("bytes=0-", 100))
        assertEquals(10L to 19L, LocalServer.byteRange("bytes=10-19", 100))
        assertEquals(90L to 99L, LocalServer.byteRange("bytes=-10", 100))
        assertEquals(50L to 99L, LocalServer.byteRange("bytes=50-5000", 100))
        assertNull(LocalServer.byteRange("bytes=100-", 100))
        assertNull(LocalServer.byteRange("bytes=20-10", 100))
        assertNull(LocalServer.byteRange("items=0-1", 100))
    }

    @Test fun aStreamedFlacGetsItsLengthWrittenIn() {
        // "fLaC", a STREAMINFO block header, then 34 bytes: 96 kHz, 2 channels, 24 bits, length unknown.
        val info = ByteArray(34)
        val v = (96000L shl 44) or (1L shl 41) or (23L shl 36)
        for (i in 0..7) info[10 + i] = (v ushr (8 * (7 - i))).toByte()
        val f = java.io.File.createTempFile("solidstate", ".flac")
        try {
            f.writeBytes("fLaC".toByteArray() + byteArrayOf(0x80.toByte(), 0, 0, 34) + info + ByteArray(100))
            Flac.writeLength(f, 200.5)
            val b = f.readBytes()
            var got = 0L
            for (i in 18..25) got = (got shl 8) or (b[i].toLong() and 0xff)
            assertEquals(96000L, got ushr 44)
            assertEquals(23L, (got ushr 36) and 31)
            assertEquals(19_248_000L, got and 0xFFFFFFFFFL)             // 200.5 s at 96 kHz
            Flac.writeLength(f, 10.0)                                   // a length already there is kept
            assertEquals(b.toList(), f.readBytes().toList())
            f.writeBytes("ID3 not a flac at all, just some bytes".toByteArray())
            Flac.writeLength(f, 10.0)
            assertEquals("ID3 not a flac at all, just some bytes", f.readText())
        } finally { f.delete() }
    }

    @Test fun theQrCodeIsAPicture() {
        val svg = Qr.svg("http://192.168.1.50:38788/ABCD-EFGH/")
        assertTrue(svg.startsWith("<svg") && svg.endsWith("</svg>") && svg.contains("h1v1h-1z"))
    }

    @Test fun theShelfSearchWantsEveryWord() {
        val store = MemoryCatalogue()
        store.put(listOf(Album("1", "Toys in the Attic", "Aerosmith", 1975, true), Album("2", "Rocks", "Aerosmith", 1976, true), Album("3", "Abbey Road", "The Beatles", 1969, true)), 1)
        assertEquals(listOf("1", "2", "3"), store.all().map { it.id })                 // by artist (Beatles under B), then year
        assertEquals(listOf("1"), store.search("aerosmith TOYS").map { it.id })
        assertEquals(0, store.search("zeppelin").size)
        assertEquals(3, store.dropOlderThan(2))
    }

    @Test fun aSavedJellyfinSignInKeepsItsShelfAndPlexNamesItsLibrary() {
        assertEquals("jellyfin|http://a:8096|u1", Account("jellyfin", "http://a:8096", "n", "u1", "sam", "t").identity)
        assertEquals("plex|http://a:32400|u1|3", Account("plex", "http://a:32400", "n", "u1", "sam", "t", "3").identity)
        val s = MemorySettings()
        Account("plex", "http://a:32400", "n", "u1", "sam", "t", "3").save(s)
        assertEquals("3", Account.load(s)!!.library)
        Account.forget(s)
        assertNull(s.get("source.library"))
        Account("jellyfin", "http://a:8096", "n", "u1", "sam", "t").save(s)
        assertEquals("", Account.load(s)!!.library)
    }

    @Test fun anErrorNoteIsNotAPictureOrASong() {
        for (t in listOf("application/json", "text/xml", "application/xml; charset=utf-8", "text/html")) assertTrue(t, LocalServer.notMedia(t))
        for (t in listOf("image/jpeg", "image/svg+xml", "audio/flac", "audio/mpeg", "application/octet-stream")) assertFalse(t, LocalServer.notMedia(t))
        assertTrue(LocalServer.saysNotFound("{\"subsonic-response\":{\"status\":\"failed\",\"error\":{\"code\":70,\"message\":\"x\"}}}"))
        assertTrue(LocalServer.saysNotFound("<subsonic-response status=\"failed\"><error code=\"70\" message=\"x\"/></subsonic-response>"))
        assertFalse(LocalServer.saysNotFound("{\"error\":{\"code\":40}}"))
        assertFalse(LocalServer.saysNotFound("{\"error\":{\"code\":700}}"))
    }

    @Test fun anotherServersListIsNeverShown() {
        val store = MemoryCatalogue()
        val jf = FakeJellyfin()
        try {
            val src = JellyfinSource(JellyfinApi(jf.base, Device("t", "d", "v"), "tok-pw"), "")
            val dir = java.io.File(System.getProperty("java.io.tmpdir"))
            val a = Library(src, store, dir, "jellyfin|a|1", offlineSmarts(dir))
            assertEquals(5, a.sync())
            assertEquals(5, Library(src, store, dir, "jellyfin|a|1", offlineSmarts(dir)).count())
            assertEquals(0, Library(src, store, dir, "jellyfin|b|1", offlineSmarts(dir)).count())
        } finally { jf.stop() }
    }
}
