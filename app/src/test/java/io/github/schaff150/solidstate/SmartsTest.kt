package io.github.schaff150.solidstate

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection

/** A pretend internet: answers by the first rule whose text is in the address, 404 otherwise. */
class FakeWeb(private vararg val rules: Pair<String, () -> Web.Reply>) : Web {
    val asked = ArrayList<String>()
    @Synchronized override fun get(url: String, maxBytes: Int): Web.Reply {
        asked.add(url)
        return rules.firstOrNull { url.contains(it.first) }?.second?.invoke() ?: Web.Reply(404, ByteArray(0), "")
    }
}

fun jsonReply(o: JSONObject) = Web.Reply(200, o.toString().toByteArray(), "application/json")

/** A music server with one album, for trying the smarts without Jellyfin. */
class OneAlbum(private val album: Album, private val songs: List<Song>) : MusicSource {
    override val kind = "test"
    override val prefix = "t"
    override fun validId(id: String) = id == album.id
    override fun test() = ServerInfo("t", "1", "t")
    override fun albums(offset: Int, limit: Int) = AlbumPage(if (offset == 0) listOf(album) else emptyList(), false)
    override fun search(text: String, limit: Int) = listOf(album)
    override fun album(id: String) = AlbumDetail(album, songs)
    override fun openCover(album: Album, width: Int): HttpURLConnection = throw java.io.IOException("no cover")
    override fun openAudio(song: Song, range: String?): HttpURLConnection = throw java.io.IOException("no audio")
    override fun openConverted(song: Song): HttpURLConnection = throw java.io.IOException("no audio")
}

class SmartsTest {
    private val group = "d03bb6b1-d7b4-38ea-974e-847cbb31dca4"
    private val vinyl = "25a7c583-e82c-4306-a7f0-ee53cd66b837"

    // ---------- a pretend MusicBrainz holding one LP ----------
    private val lp = listOf(
        "A1" to ("Toys in the Attic" to 185), "A2" to ("Uncle Salty" to 250), "A3" to ("Adam's Apple" to 274),
        "A4" to ("Walk This Way" to 220), "A5" to ("Big Ten Inch Record" to 136),
        "B1" to ("Sweet Emotion" to 274), "B2" to ("No More No More" to 274), "B3" to ("Round and Round" to 303),
        "B4" to ("You See Me Crying" to 312),
    )

    private fun listing() = JSONObject().put(
        "releases",
        JSONArray()
            .put(   // a later CD: never the pressing, but it shows the release group's first year
                JSONObject().put("id", "00000000-0000-4000-8000-000000000001").put("date", "1993").put("status", "Official").put("country", "US")
                    .put("media", JSONArray().put(JSONObject().put("format", "CD")))
                    .put("release-group", JSONObject().put("id", group).put("first-release-date", "1975-04-08"))
                    .put("label-info", JSONArray().put(JSONObject().put("label", JSONObject().put("name", "Columbia"))))
            )
            .put(
                JSONObject().put("id", vinyl).put("date", "1975").put("status", "Official").put("country", "US")
                    .put("media", JSONArray().put(JSONObject().put("format", "12\" Vinyl")))
                    .put("release-group", JSONObject().put("id", group).put("first-release-date", "1975-04-08"))
                    .put("label-info", JSONArray().put(JSONObject().put("label", JSONObject().put("name", "Columbia"))))
            )
    )

    private fun release(): JSONObject {
        val tracks = JSONArray()
        for ((pos, t) in lp) {
            tracks.put(
                JSONObject().put("number", pos).put("title", t.first).put("length", t.second * 1000)
                    .put("artist-credit", JSONArray().put(JSONObject().put("name", "Aerosmith")))
                    .put(
                        "recording",
                        JSONObject().put(
                            "relations",
                            JSONArray()
                                .put(JSONObject().put("type", "instrument").put("attributes", JSONArray().put("guitar")).put("artist", JSONObject().put("name", "Joe Perry")))
                                .put(JSONObject().put("type", "vocal").put("attributes", JSONArray().put("background vocals")).put("artist", JSONObject().put("name", "Brad Whitford")))
                                .put(JSONObject().put("type", "creative direction").put("artist", JSONObject().put("name", "Nobody Shown")))
                                .put(
                                    JSONObject().put("type", "performance").put(
                                        "work",
                                        JSONObject().put("relations", JSONArray().put(JSONObject().put("type", "writer").put("artist", JSONObject().put("name", "Steven Tyler"))))
                                    )
                                )
                        )
                    )
            )
        }
        return JSONObject().put("id", vinyl).put("date", "1975-04-08").put("country", "US")
            .put("artist-credit", JSONArray().put(JSONObject().put("name", "Aerosmith")))
            .put("label-info", JSONArray().put(JSONObject().put("label", JSONObject().put("name", "Columbia")).put("catalog-number", "PC 33479")))
            .put("media", JSONArray().put(JSONObject().put("format", "12\" Vinyl").put("tracks", tracks)))
            .put("relations", JSONArray().put(JSONObject().put("type", "producer").put("artist", JSONObject().put("name", "Jack Douglas"))))
            .put("genres", JSONArray().put(JSONObject().put("name", "hard rock").put("count", 9)).put(JSONObject().put("name", "rock").put("count", 4)))
            .put("release-group", JSONObject().put("id", group).put("first-release-date", "1975-04-08"))
    }

    private fun musicBrainz() = FakeWeb(
        "release-group?query=" to { jsonReply(JSONObject().put("release-groups", JSONArray().put(
            JSONObject().put("id", group).put("score", 100).put("title", "Toys in the Attic").put("primary-type", "Album")
                .put("artist-credit", JSONArray().put(JSONObject().put("name", "Aerosmith")))
        ))) },
        "release?release-group=$group" to { jsonReply(listing()) },
        "musicbrainz.org/ws/2/release/$vinyl" to { jsonReply(release()) },
        "coverartarchive.org/release/$vinyl" to { jsonReply(JSONObject().put("images", JSONArray()
            .put(JSONObject().put("front", true).put("types", JSONArray().put("Front")).put("thumbnails", JSONObject().put("1200", "http://coverartarchive.org/release/x/1-1200.jpg")))
            .put(JSONObject().put("front", false).put("types", JSONArray().put("Back")).put("image", "https://coverartarchive.org/release/x/2.jpg"))
        )) },
    )

    // ---------- the album as a music server would hand it over: a 2014 remaster with a bonus song ----------
    private fun song(n: Int, title: String, secs: Int, disc: Int = 1) = Song("s$n", title, secs.toDouble(), disc, n, listOf("Aerosmith"))
    private val songs = listOf(
        song(1, "Toys in the Attic (Remastered)", 186), song(2, "Uncle Salty", 251), song(3, "Adam's Apple", 275),
        song(4, "Walk This Way - 2014 Remaster", 221), song(5, "Big Ten Inch Record", 137), song(6, "Sweet Emotion", 275),
        song(7, "No More No More", 275), song(8, "You See Me Crying", 313), song(9, "Walk This Way (Live)", 340),
    )
    private fun album(mbGroup: String? = group) = Album("a1", "Toys in the Attic (Remastered)", "Aerosmith", 2014, false, mbGroup = mbGroup)

    private fun tmp() = File(System.getProperty("java.io.tmpdir"), "solidstate-smarts-" + System.nanoTime())

    @Test fun namesAreComparedTheWayTheOriginalMatcherDid() {
        assertEquals(0.75, Text.ratio("abcd", "bcde"), 1e-9)
        assertEquals(1.0, Text.ratio("", ""), 1e-9)
        assertEquals(0.0, Text.ratio("abc", "xyz"), 1e-9)
        assertEquals("walkthisway", Text.norm("Walk This Way (Remastered 2014)"))
        assertEquals("beyonce", Text.norm("Beyoncé [Live]"))
    }

    @Test fun tagClutterComesOffTitles() {
        assertEquals("Walk This Way", Titles.song("Walk This Way (Remastered 2017)"))
        assertEquals("Walk This Way", Titles.song("Walk This Way - 2014 Remaster"))
        assertEquals("Dream On", Titles.song("Dream On (Album Version)"))
        assertEquals("Help!", Titles.song("Help! [Mono]"))
        assertEquals("Walk This Way (Live)", Titles.song("Walk This Way (Live)"))
        assertEquals("Hey Jude (Single Version)", Titles.song("Hey Jude (Single Version)"))
        assertEquals("1999", Titles.song("1999"))
        assertEquals("Rumours", Titles.album("Rumours (Super Deluxe)"))
        assertEquals("Weezer (Blue Album)", Titles.album("Weezer (Blue Album)"))
    }

    @Test fun songsAreMatchedByTitleThenRunningTimeThenOrder() {
        fun h(t: String, s: Int) = Pressings.Have(t, t, s.toDouble())
        val record = listOf(h("Intro", 60), h("Walk This Way", 220), h("Sweet Emotion", 274), h("Train Kept A-Rollin'", 333), h("Outro", 45))
        val files = listOf(
            h("Walk This Way (Live)", 300), h("Opening", 61), h("Walk This Way - Remastered", 221),
            h("Sweet Emotion", 275), h("Train Kept a Rollin", 334), h("Closing Theme", 46),
        )
        val m = Pressings.match(record, files)
        assertEquals(2, m[1])                 // the studio take, not the live one: the running time broke the tie
        assertEquals(3, m[2])
        assertEquals(4, m[3])
        assertEquals(1, m[0])                 // retitled, but the only song left of that length
        assertEquals(5, m[4])
        // another album altogether: nothing is paired up by order alone
        assertTrue(Pressings.match(record, listOf(h("One", 60), h("Two", 220), h("Three", 274), h("Four", 333), h("Five", 45))).isEmpty())
    }

    @Test fun aPressingGivesItsSidesCreditsAndFirstYear() {
        val web = musicBrainz()
        val have = songs.map { Pressings.Have(it.id, Titles.song(it.title), it.seconds) }
        val got = Pressings(web).find("Toys in the Attic (Remastered)", "Aerosmith", null, null, listOf(have))!!   // no ids: found by name
        assertEquals(1975, got.getInt("original_year"))
        assertEquals("Columbia", got.getJSONObject("pressing").getString("label"))
        assertEquals("PC 33479", got.getJSONObject("pressing").getString("catno"))
        assertEquals(8, got.getInt("matched"))
        assertEquals(9, got.getInt("of"))
        val tracks = got.getJSONArray("tracks").objects()
        assertEquals(listOf("A1", "A2", "A3", "A4", "A5", "B1", "B2", "B3", "B4"), tracks.map { it.getString("pos") })
        assertEquals("s4", tracks[3].getString("song"))                    // the studio Walk This Way, not the live bonus
        assertTrue(tracks[7].isNull("song"))                               // Round and Round is not on the server
        assertEquals(0, tracks[0].getJSONArray("artists").length())        // the album's own artist is not repeated per song
        val credits = tracks[0].getJSONArray("credits").objects().map { it.getString("role") + ": " + it.getString("name") }
        assertEquals(listOf("Guitar: Joe Perry", "Backing Vocals: Brad Whitford", "Written-By: Steven Tyler"), credits)
        assertEquals("Producer", got.getJSONArray("credits").getJSONObject(0).getString("role"))
        assertEquals(listOf("Hard Rock", "Rock"), got.getJSONArray("genres").strings())
        val images = got.getJSONArray("images").objects()
        assertEquals("https://coverartarchive.org/release/x/1-1200.jpg", images[0].getString("uri"))
        assertEquals("primary", images[0].getString("type"))
        assertEquals("Back", images[1].getString("cap"))
    }

    @Test fun anAlbumWithNoVinylPressingStillGetsItsFirstYear() {
        val web = FakeWeb("release?release-group=$group" to { jsonReply(JSONObject().put("releases", JSONArray().put(listing().getJSONArray("releases").get(0)))) })
        val got = Pressings(web).find("Toys in the Attic", "Aerosmith", null, group, listOf(emptyList()))!!
        assertEquals(1975, got.getInt("original_year"))
        assertEquals("Columbia", got.getString("label"))
        assertFalse(got.has("tracks"))
        assertNull(Pressings(FakeWeb()).find("Nobody Knows This", "No One", null, null, listOf(emptyList())))
    }

    @Test fun anOpenedAlbumBecomesTheRecord() {
        val dir = tmp()
        val web = musicBrainz()
        val store = MemoryCatalogue()
        val lib = Library(OneAlbum(album(), songs), store, File(dir, "cache"), "test|1", offlineSmarts(dir, web))
        lib.sync()
        assertEquals(2014, lib.shelf().getJSONObject(0).getInt("year"))
        val before = lib.version()
        // before it is opened the page is told at once what is known: the tags' year, and that a lookup is still to come
        assertEquals("mod", lib.brief("t-a1")!!.getString("deck"))
        assertFalse(lib.brief("t-a1")!!.getBoolean("known"))
        assertNull(lib.brief("t-nope"))

        val rec = lib.open("t-a1")!!
        val j = rec.json
        assertEquals("Toys in the Attic", j.getString("title"))
        assertEquals(1975, j.getInt("original_year"))
        assertEquals("hifi", j.getString("deck"))                          // the Seventies deck, not the modern one
        assertEquals("musicbrainz", j.getString("sides_from"))
        assertEquals("Columbia", j.getJSONObject("pressing").getString("label"))
        assertEquals("#c1272d", j.getJSONObject("label_colour").getString("bg"))
        val tracks = j.getJSONArray("tracks").objects()
        assertEquals(listOf("A1", "A2", "A3", "A4", "A5", "B1", "B2", "B4", "C1"), tracks.map { it.getString("pos") })
        assertEquals("Walk This Way", tracks[3].getString("title"))
        assertEquals("Walk This Way (Live)", tracks[8].getString("title")) // the bonus song follows on its own side
        assertEquals("s9", rec.songs.getValue("C1").id)
        assertEquals("s8", rec.songs.getValue("B4").id)
        val d = j.getJSONObject("differences")
        assertEquals(listOf("Round and Round"), d.getJSONArray("lp_missing").strings())
        assertEquals(1, d.getInt("extra"))
        assertEquals(listOf("C"), d.getJSONArray("extra_sides").strings())

        // the shelf now files it under 1975, and tells the page it changed
        assertEquals(1975, lib.shelf().getJSONObject(0).getInt("year"))
        assertEquals("hifi", lib.shelf().getJSONObject(0).getString("deck"))
        assertTrue(before != lib.version())
        assertEquals("hifi", lib.brief("t-a1")!!.getString("deck"))
        assertTrue(lib.brief("t-a1")!!.getBoolean("known"))

        // opened again, even by a fresh start of the app: nothing is asked of MusicBrainz a second time
        val asked = web.asked.size
        val again = Library(OneAlbum(album(), songs), store, File(dir, "cache"), "test|1", offlineSmarts(dir, web))
        assertEquals("musicbrainz", again.open("t-a1")!!.json.getString("sides_from"))
        assertEquals(1975, again.shelf().getJSONObject(0).getInt("year"))
        assertEquals(asked, web.asked.size)
        dir.deleteRecursively()
    }

    @Test fun withNoInternetTheRecordStillPlays() {
        val dir = tmp()
        val lib = Library(OneAlbum(album(), songs), MemoryCatalogue(), File(dir, "cache"), "test|1", offlineSmarts(dir))
        val j = lib.open("t-a1")!!.json
        assertEquals("running time", j.getString("sides_from"))
        assertEquals(2014, j.getInt("original_year"))
        assertEquals(9, j.getJSONArray("tracks").length())
        assertEquals("Walk This Way", j.getJSONArray("tracks").getJSONObject(3).getString("title"))
        assertTrue(j.isNull("label_colour"))
        assertFalse(j.has("differences"))
        // the sleeve and facts fall back to nothing rather than failing
        val x = lib.extras("t-a1")!!
        assertEquals(0, x.getJSONArray("facts").length())
        dir.deleteRecursively()
    }

    // ---------- facts ----------
    private val article = """
        Toys in the Attic is the third studio album by American rock band Aerosmith, released in April 1975 by Columbia Records.

        == Background ==
        For the previous record the band had used songs written over several years on the road in clubs.
        This was the first time they had to write an album from nothing.

        == Recording ==
        The album was recorded at the Record Plant in New York City in early 1975 with producer Jack Douglas.
        Steven Tyler said, "We were living in the studio for weeks and never wanted to leave that room."

        == Songs ==
        The riff of "Walk This Way" came to Joe Perry during a soundcheck in Honolulu, and the lyrics were written on a stairwell wall.
        The band took the title of "Walk This Way" from a line in the film Young Frankenstein, which they had seen the night before.

        == Track listing ==
        All songs written by the band and listed here in order of appearance on the record.

        == Personnel ==
        Steven Tyler sang lead vocals and played harmonica and percussion on the whole of the record.
    """.trimIndent()

    @Test fun cardsComeFromTheArticleInItsOwnWords() {
        val record = JSONObject().put("title", "Toys in the Attic").put("artist", "Aerosmith")
            .put("tracks", JSONArray().put(JSONObject().put("pos", "A4").put("title", "Walk This Way")).put(JSONObject().put("pos", "B1").put("title", "Sweet Emotion")))
            .put("credits", JSONArray().put(JSONObject().put("role", "Producer").put("name", "Jack Douglas")))
            .put("genres", JSONArray().put("Hard Rock"))
            .put("differences", JSONObject().put("extra", 1).put("extra_sides", JSONArray().put("C")).put("lp_missing", JSONArray().put("Round and Round")))
        val summary = "Toys in the Attic is the third studio album by American rock band Aerosmith, released in April 1975 by Columbia Records."
        val about = "Aerosmith is an American rock band formed in Boston in 1970. Chicago is a city, though."
        val (cards, songs) = Facts.build(record, summary, article, about)
        val heads = cards.map { it.head }
        assertEquals("Not quite the LP", heads[0])
        assertTrue(cards[0].lines[0].startsWith("Your copy has 1 song the LP didn't; it plays on side C"))
        assertEquals("Toys in the Attic", heads[1])
        assertTrue(heads.containsAll(listOf("In the studio", "About Aerosmith", "Behind the glass", "Filed under")))
        assertFalse("the track list is not a story", heads.contains("Track listing"))
        assertFalse(cards.any { c -> c.lines.any { it.contains("Steven Tyler sang lead") } })
        assertEquals("Produced by Jack Douglas.", cards.first { it.head == "Behind the glass" }.lines[0])
        assertEquals(Facts.WIKIPEDIA, cards[1].src)
        // what the article says about a song waits for that song, and is not also a card
        assertEquals(setOf("A4"), songs.keys)
        assertTrue(songs.getValue("A4")[0].contains("Walk This Way"))
        assertFalse(cards.any { c -> c.lines.any { it.contains("Honolulu") } })
        // sentences do not break after "Sgt." or an initial
        assertEquals(2, Facts.sentences("Sgt. Pepper's Lonely Hearts Club Band was produced by George M. Martin in London. It came out in 1967 to wide acclaim.").size)
        // or inside an opus number
        assertEquals("The Planets, Op. 32, is a seven-movement orchestral suite.", Facts.sentences("The Planets, Op. 32, is a seven-movement orchestral suite. It was first performed in London in 1918.")[0])
    }

    @Test fun theAlbumsOwnWikipediaPageIsPicked() {
        fun page(title: String, extract: String) = jsonReply(JSONObject().put("title", title).put("extract", extract).put("type", "standard"))
        val web = FakeWeb(
            "summary/Against_the_Wind_%28Bob_Seger_album%29" to { Web.Reply(404, ByteArray(0), "") },
            "summary/Against_the_Wind_%28album%29" to { page("Against the Wind (album)", "Against the Wind is the eleventh studio album by Bob Seger, released in 1980.") },
            "summary/Against_the_Wind" to { page("Against the Wind (song)", "\"Against the Wind\" is a song by Bob Seger from the 1980 album of the same name.") },
            "prop=extracts" to { jsonReply(JSONObject().put("query", JSONObject().put("pages", JSONArray().put(JSONObject().put("extract", "Lead.\n\n== Recording ==\nText."))))) },
        )
        val dir = tmp()
        val e = Enricher(web, dir)
        val wiki = e.wikipedia("k", "Bob Seger", "Against the Wind", 1980)!!
        assertEquals("Against the Wind (album)", wiki.getString("title"))
        assertTrue(e.article("k", "Against the Wind (album)")!!.contains("== Recording =="))
        val asked = web.asked.size
        assertNotNull(e.wikipedia("k", "Bob Seger", "Against the Wind", 1980))     // kept: not asked again
        assertEquals(asked, web.asked.size)
        // a busy Wikipedia is not remembered as "no page"
        val busy = Enricher(FakeWeb("wikipedia" to { Web.Reply(429, ByteArray(0), "") }), tmp())
        assertNull(busy.wikipedia("k", "Bob Seger", "Against the Wind", 1980))
        dir.deleteRecursively()
    }

    // ---------- labels and pictures ----------
    @Test fun aKnownRecordCompanyGetsItsColourAndReadableInk() {
        assertEquals("#c1272d", LabelColours.forLabel("Columbia Records")!!.getString("bg"))
        assertEquals("#ece8e0", LabelColours.forLabel("Columbia")!!.getString("ink"))
        assertEquals("#1a1a1a", LabelColours.forLabel("Tamla")!!.getString("ink"))
        assertNotNull(LabelColours.forLabel("Warner Bros. Records Inc."))
        assertNotNull(LabelColours.forLabel("A&M Records"))
        assertNotNull(LabelColours.forLabel("Philadelphia International Records"))
        assertNull(LabelColours.forLabel("Somebody's Bedroom Tapes"))
        assertNull(LabelColours.forLabel(null))
    }

    @Test fun anyOtherLabelTakesTheCoversMainColour() {
        // mostly white paper with a strong blue block: the blue is the colour, not the average
        val px = IntArray(576) { if (it < 400) 0xf4f4f0 else if (it < 560) 0x2050c0 else 0x101010 }
        val bg = LabelColours.fromPixels(px)!!
        val n = bg.removePrefix("#").toInt(16)
        assertTrue("blue wins in $bg", (n and 255) > (n shr 16 and 255) + 60)
        // a black-and-white cover: a charcoal label, light ink
        val grey = LabelColours.fromPixels(IntArray(576) { if (it % 2 == 0) 0xeeeeee else 0x222222 })!!
        val g = grey.removePrefix("#").toInt(16)
        assertTrue("charcoal, got $grey", (g shr 16 and 255) < 110 && Math.abs((g shr 16 and 255) - (g and 255)) < 12)
        assertEquals("#ece8e0", LabelColours.ink(grey))
        assertNull(LabelColours.fromPixels(IntArray(0)))
    }

    @Test fun theFrontIsTheServersCoverThenTheArchivesThenADrawnSleeve() {
        val dir = tmp()
        val smarts = offlineSmarts(dir)
        val rec = JSONObject().put("artist", "Aerosmith").put("title", "Toys in the Attic")
        fun scan(type: String, n: Int) = JSONObject().put("type", type).put("uri", "https://coverartarchive.org/release/x/$n.jpg").put("cap", if (type == "primary") "Front" else "Back")
        val scans = JSONArray().put(scan("secondary", 1)).put(scan("primary", 2))
        // an iTunes answer kept by an older version is dropped, and iTunes is never asked
        val old = File(dir, "smarts/facts/a1.itunes.json").apply { parentFile.mkdirs(); writeText("{\"url\":\"https://is1-ssl.mzstatic.com/x.jpg\"}") }
        try {
            val server = smarts.extras("t-a1", "a1", rec, scans, cover = "/api/records/t-a1/cover?v=t1").getJSONArray("slides").objects()
            assertFalse(old.exists())
            assertEquals("the server's cover, at its versioned address", "/api/records/t-a1/cover?v=t1", server[0].getString("src"))
            assertEquals("Front cover", server[0].getString("cap"))
            assertEquals("the archive's own front is not shown twice", 2, server.size)
            assertTrue(server.none { it.getString("src").contains("mzstatic") })

            val archive = smarts.extras("t-a1", "a1", rec, scans, cover = null).getJSONArray("slides").objects()
            assertEquals("the archive's front leads when the server has no cover", "/api/img?u=" + java.net.URLEncoder.encode("https://coverartarchive.org/release/x/2.jpg", "UTF-8"), archive[0].getString("src"))
            assertEquals("Front cover", archive[0].getString("cap"))
            assertEquals(2, archive.size)

            val drawn = smarts.extras("t-a1", "a1", rec, JSONArray(), cover = null).getJSONArray("slides").objects()
            assertEquals(listOf("/api/records/t-a1/cover"), drawn.map { it.getString("src") })
        } finally { dir.deleteRecursively() }
    }

    @Test fun picturesAreKeptUnderACapAndOnlyFromKnownSites() {
        val dir = tmp()
        val web = FakeWeb("ia9.us.archive.org" to { Web.Reply(200, "<html>".toByteArray(), "text/html") }, "archive.org" to { Web.Reply(200, ByteArray(400), "image/jpeg") })
        val cache = ImageCache(dir, web, capBytes = 1000)
        assertNull(cache.get("https://example.com/a.jpg"))
        assertNull(cache.get("http://coverartarchive.org/a.jpg"))
        assertNull(cache.get("https://coverartarchive.org.evil.example/a.jpg"))
        assertNull("iTunes covers are no longer fetched", cache.get("https://is1-ssl.mzstatic.com/a.jpg"))
        assertNull("not a picture", cache.get("https://ia9.us.archive.org/a.jpg"))
        assertEquals(0, web.asked.count { it.contains("example") || it.contains("mzstatic") })
        val first = cache.get("https://coverartarchive.org/release/x/1.jpg")!!
        assertEquals("image/jpeg", first.second)
        first.first.setLastModified(1_000_000)                              // looked at long ago
        cache.get("https://coverartarchive.org/release/x/2.jpg")
        cache.get("https://ia800.us.archive.org/3.jpg")
        assertFalse("the oldest picture made room", first.first.exists())
        assertEquals(2, dir.listFiles { f -> !f.name.contains('.') }!!.size)
        val asked = web.asked.size
        assertNotNull(cache.get("https://coverartarchive.org/release/x/2.jpg"))
        assertEquals(asked, web.asked.size)
        dir.deleteRecursively()
    }
}
