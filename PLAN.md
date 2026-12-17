# SolidState for Android TV: phased build plan

Written 2026-12-11. Store rules and API terms quoted here were checked that week and change often;
re-check each one when its phase starts.

## Goal

A free, standalone Android TV app on the Play Store. It plays albums from the user's own music
server (Navidrome, Jellyfin, Emby, Plex) on the animated deck, with sides, flips, facts and sleeve art.
Nothing to install on a server: the user enters their music server in settings and that's it.

**Not in this plan:** YouTube Music and Spotify (can't ship on the Play Store), Apple TV (a native
rewrite, decided after release), Apple Music, Fire TV, controlling the TV from a phone.

**Where it comes from.** The deck page began in an earlier player of the author's, a page served by a
Python program on a home server ("the server version" below). SolidState is a separate app with its own
package id, `io.github.schaff150.solidstate`, and needs no such program.

## How it fits together

Today a 232-line TV shell shows a page served by the Python server. The new app keeps the page and
moves the server's job inside the app:

    Android TV app
    ├─ Deck page (copied from web/, bundled in the app)      draws the deck, plays the audio
    ├─ In-app service (Kotlin, answers the same /api/ routes) replaces the Python server
    │    ├─ Music source: Navidrome / Jellyfin / Plex         albums, songs, covers, audio
    │    ├─ Vinyl smarts: MusicBrainz sides, facts, labels    ported from server/*.py
    │    └─ Cache on the TV: catalogue, lookups, images
    └─ Native shell: remote, voice search, settings screens

The in-app service listens only inside the TV itself (127.0.0.1). The page asks it for
`/api/records`, `/api/audio/...` and so on, exactly as it asked the Python server. Two reasons
for this shape:

- **The deck code barely changes.** `app.js` (needle, hand-offs, flips, meters) is the most tuned
  and debugged part of the project. It keeps talking to the same routes.
- **The meters keep working.** They read the audio in the page, which only works when the audio
  comes from the page's own address. The service passes the music server's audio through, so it does.

Fallback if page audio misbehaves on other TVs: play through Android's own player (Media3) and feed
levels to the page. More work, so only if Phase 0 or device testing shows it is needed.

## Phase 0: prove it on the TV

The risky parts first, with throwaway code.

- New Gradle project here (Kotlin), named SolidState, package id
  `io.github.schaff150.solidstate`.
- Copy `web/` in. Strip the YouTube Music search, the now-playing reports and the rescan button.
  (Copied on 2026-12-10 into `app/src/main/assets/web`.)
- In-app service serving the bundled page and one hard-coded album from the Jellyfin server, with
  audio passed through (seeking included).
- Settle where the new app is built (see Decisions).
- Open a Play developer account now ($25; identity checks can take days).

**Done when:** on the Streamer, with the server version stopped, one album plays
both sides: 60 fps, meters moving, song hand-offs and Flip working.

**Decides:** page audio (planned) or native player (fallback).

**Status (2026-12-11):** built, and installed on the Streamer (not yet opened there). Checked off
the TV: the app's real service was run on the home server (`buildhost/devserve.sh`) with the deck
page open in a desktop browser. Shelf (132 albums with covers), play, seeking, song hand-off, end
of side, Flip, and the TV layout with remote keys all work, and the meters get a signal.

**Result (2026-12-11): passed.** Tried on the Streamer (Google TV Streamer, Android 14, WebView
158) and judged to work and look the same as the server version. The TV's own figures agree: about
11,000 frames drawn at 60 Hz with 1% late, no crashes, about 80 MB of memory. The app has no link
to the server version; it talks only to itself and to Jellyfin. **Decision: page
audio stays; the native player fallback is not needed.**

## Phase 1: first music server and the shelf

- A common `MusicSource` contract: test connection, list albums (paged), search, album detail
  (songs, lengths, disc and track numbers, MusicBrainz ids where the server has them), cover, audio.
- First implementation: Jellyfin, tested against the existing Jellyfin library.
- Catalogue cache on the TV (SQLite), refreshed in the background.
- Sides cut by running time (port of the balanced, even-sides cut in `musicbrainz.py`).
- Setup screen for the remote: address, then Quick Connect (a code approved on the phone) or user
  and password, Test button. Sign-in kept encrypted.
- Ask the server to convert formats the page can't play (ALAC, DSD, very high-rate files).

**Done when:** fresh install, enter a server, the shelf fills, any album plays with flips.

**Setup from a phone (added 2026-12-11).** Settings will grow (server addresses, sign-ins, keys),
and typing with a remote is slow, so every settings screen can also be filled in from a phone, with
no server of ours involved. While the setup screen is showing, the TV serves one small page on its
own home-network address and shows a QR code that links to it (`PhoneDoor.kt`). The phone types;
the TV does the rest. The rules it keeps:

- The page comes from the TV and talks only to the TV. It loads nothing from the internet.
- The link carries a random code (also shown as text, `192.168.x.x:38788/ABCD-EFGH`). Twenty wrong
  codes shut the door.
- The door is open only while the setup screen is in front; it shuts a minute after a sign-in and
  after ten minutes regardless.
- A phone may connect a server and nothing else: no music, no album list, no sign-out, and the
  saved sign-in is never sent to any page.
- A password goes phone to TV to music server over the home network, in the clear, like the
  server's own web page does on plain http. It is used once and not kept; the TV keeps only the
  token the server hands back, encrypted. Quick Connect avoids the password altogether and is
  offered first.

Later settings (Navidrome, Plex, Discogs) go through the same door.

**Status (2026-12-11): built; first sign-in on the TV still to do.** In the app: the `MusicSource`
contract with Jellyfin behind it, the album list kept in SQLite and refreshed at launch and every
few minutes, the setup screen (servers found on the network, Quick Connect, name and password,
the phone door), the sign-in token encrypted with an Android keystore key, and conversion by the
server for what the page can't play (the converted file is kept on the TV, up to 500 MB, so
seeking works). The Phase 0 test key is no longer built into the app.

Checked with the app's real service on the home server and a desktop browser, against the real
Jellyfin: the server is found on the network, a Quick Connect code is issued, the phone page opens
from the door and shows the same sign-in, the shelf (132 albums) comes from the cache, a 24-bit
192 kHz album is converted to 96 kHz and plays and seeks with the right length. 25 unit tests cover
sign-in (against a pretend Jellyfin), paging, the door's rules, and the small parts.

**Result (2026-12-11): passed on the Streamer.** Fresh launch showed the setup screen, Quick
Connect signed in, the shelf filled and records play. Not yet tried there: name and password with
the TV's keyboard, and the QR page from a phone.

## Phase 2: the vinyl smarts

Port of `musicbrainz.py`, `enrich.py`, the matching in `catalog.py` and the label drawing.

- **Real side breaks:** find a vinyl pressing on MusicBrainz (by id when the server gives one, by
  search otherwise), match its songs to the server's by title, then running time, then order.
  Songs not on the LP follow on their own sides, as now.
- **Facts and sleeve:** Wikipedia story cards and song notes, artist card, iTunes high-resolution
  front, Cover Art Archive scans. Show the credits Wikipedia and MusicBrainz ask for.
- **Label colour:** a built-in table of well-known record labels and their classic colours; the
  cover's dominant colour when the label isn't in the table. The page already draws the label and
  picks the ink.
- **Good manners:** MusicBrainz allows one request a second and wants the app named in each
  request. Look up an album when it is first opened, keep the answer for good.
- Image cache with a size cap.
- **Original year:** the music server gives the year in the file's tags, which for a remaster is
  the reissue year (Toys in the Attic came back as 2014, so it got the modern deck). Take the
  first-release year from MusicBrainz; Jellyfin already supplies the MusicBrainz ids.
- **Song titles:** drop tag clutter such as "(Album Version)" and "(Remastered 2017)" for display.

**Done when:** an album from the music server looks as complete as a "discovered" library album
does on the server version, apart from photographed labels.

**Status (2026-12-11): built; installed on the Streamer (0.2.0-dev, version 6), not yet opened
there.** In the app:

- `Pressings.kt`: the MusicBrainz lookup. By the server's MusicBrainz ids when it has them, by
  name otherwise. One request a second, and the app names itself in each. Songs are matched by
  title, then running time, then order; songs the LP lacked follow on their own sides.
- `Smarts.kt`: an album is looked up the first time it is opened and the answer is kept on the TV
  for good ("not on MusicBrainz" is asked again after 30 days). With no internet the record plays
  with sides cut by running time and the lookup waits for next time.
- The first-release year replaces the reissue year on the record, for the deck choice, and on the
  shelf once the album has been opened.
- `Facts.kt`, `Enrich.kt`: Wikipedia story cards, song notes and the artist card, the iTunes
  high-resolution front, Cover Art Archive scans. Each card names its source; Wikipedia's carry
  its licence ("Wikipedia (CC BY-SA)").
- `LabelColours.kt`: about 85 well-known record companies with one representative colour each;
  otherwise the cover's main colour.
- Pictures from outside are kept on the TV up to 200 MB, oldest-viewed first out, and only from
  the few sites the lookups use.
- Song titles lose "(Remastered 2017)", "(Album Version)", "- Mono" and the like.

Checked with the app's real service on the home server against the real Jellyfin: of ten albums
opened, eight got a real pressing's sides (Toys in the Attic 2014 became 1975 on Columbia with
nine of nine songs matched; a deluxe Sgt. Pepper's got the LP's two sides and its 18 extra songs
on four more), two had no vinyl pressing on MusicBrainz and kept running-time sides. Facts, song
notes and sleeve scans arrive. 37 unit tests in all cover the matching, a pretend MusicBrainz and
Wikipedia, the cards, the colours and the picture cache; the tests never go online.

Found while building, for later:

- **The first opening of an album waits 3 to 8 seconds** for MusicBrainz (one request a second).
  Later openings are instant. Tried on the TV (2026-12-11) and the wait itself is fine, but the
  screen looked stuck and the Seventies deck showed first whatever the record. Now (0.2.1-dev) the
  cover goes up at once with a note of what is being fetched, and the deck is settled before the
  record arrives: from the last time that record was open, else from what the shelf knows of it
  (`/api/records/<id>/brief`). Only a reissue whose tags put it in the wrong era changes deck
  after its first lookup, and that change fades.
- **iTunes covers:** Apple's terms for its search results are written for apps that link to its
  store. Read them in the Phase 5 artwork check; the fallback is the music server's own cover.
  **Read on 2026-12-13 and removed** (see Phase 6).
- **The address the app gives MusicBrainz and Wikipedia** is `github.com/schaff150/solidstate`
  (`RealWeb` in `Web.kt`). It has to exist before strangers use the app.
- A credits and licences screen is still Phase 5; for now the source line on each card carries it.

## Phase 3: Navidrome, Plex and Emby

Emby was added on 2026-12-12: it has a large number of users, and Jellyfin began as a copy of it,
so most of the Jellyfin code serves both.

- **Navidrome:** through the Subsonic/OpenSubsonic API, so one integration also covers Gonic,
  Airsonic, Ampache and others. Tested against a Navidrome container on the home server, pointed
  at the same music files as Jellyfin.
- **Plex:** link code through plex.tv, then pick the server and music library. Built from Plex's
  published API with no Plex server here, so it ships marked as untested until outside testers
  confirm it.
- One active source at a time in v1; the contract leaves room for several.

**Done when:** the same album plays the same way from Jellyfin and Navidrome, and at least one
outside tester has played a record from Plex.

**Status (2026-12-12): built (0.3.0-dev, version 34) and installed on the Streamer; signed in to
the real Navidrome and played from it. Not yet tried against a real Plex or Emby server.** The
Navidrome used is version 0.65.0. In the app:

- `Subsonic.kt`: any Subsonic or OpenSubsonic server (Navidrome, Gonic, Airsonic, Ampache). Sign-in
  is a name and password; the password makes a salt and token and only those are kept, encrypted.
  They work as a password for that one server's music API. A server that only takes plain passwords
  (some LDAP set-ups) is turned away with a message.
- `Plex.kt`: a four-character code typed at plex.tv/link, then the server and the music library,
  chosen by the app when there is only one. The token travels in a header, never in an address.
  The setup screen says Plex has not been tried on a real server yet.
- Emby, inside `Jellyfin.kt` (a `Flavour` switch says which of the two is being spoken to): name
  and password only, since Emby has no Quick Connect. Checked against Emby's published API
  reference; the setup screen says it has not been tried on a real Emby server yet.
- `ServerHttp.kt`: the plain HTTP shared by every kind of server.
- Setup: a typed address is asked "Jellyfin?" then "Subsonic?"; with no port, 8096 then 4533 are
  tried first. "Connect Plex" sits beside Connect. The phone page offers the same steps.
- Finding Subsonic servers: they answer no broadcast, so while the Jellyfin and Emby broadcast
  waits, ports 4533, 4747 and 4040 are tried on the 254 addresses of the TV's home network and
  whatever listens is asked whether it is a Subsonic server (`Net.listening`,
  `Setup.sweepForSubsonic`). About 1.5 seconds. Tried from the home server with the dev service: it found
  Jellyfin and Navidrome. Seen on the Streamer's setup screen the same day: Navidrome was listed.
- Songs the page can't play: a Subsonic server is asked for FLAC, and for MP3 at 320 kbps when it
  has no FLAC converter (most don't out of the box). Plex is asked for MP3.
- Songs converted for one server are thrown away when another is connected.
- The dev service can start signed in to a Subsonic server (`subsonic.*` in `dev.properties`).

64 unit tests in all, against pretend Jellyfin, Emby, Subsonic and Plex servers; none goes online.

**High-resolution files (looked into 2026-12-12).** The Streamer's ordinary sound output, the one
the page uses, is 48 kHz 16-bit whatever it is given (read from the TV's own audio settings). So
asking a server to bring 192 kHz down to 96 kHz gained nothing, and on a Subsonic server it cost a
lot: with no lossless converter to ask for, the album arrived as 320 kbps MP3. Now a FLAC or WAV up
to 192 kHz is passed to the page as it is, from every kind of server; only files above that, and
formats the page can't read, are still converted. **Confirmed on the Streamer (2026-12-12, 0.3.1-dev, version 35):** a 24-bit/192 kHz album from
Navidrome played well, and Navidrome's log shows each song sent as the original file.

Real high-resolution output needs a native player (see the planned test below): the Streamer has a second, direct
output that takes 44.1, 48, 96 and 192 kHz at up to 32 bits (not 88.2 or 176.4). Not started. To
find out first, with a throwaway test: whether sound on that output leaves the box at its own rate
or is brought to 48 kHz by the Dolby stage, and whether the page's needle and crackle sounds can
play beside it. The meters would have to be fed from the native side. Navidrome 0.65 also offers
OpenSubsonic's `getTranscodeDecision`, untried here.

### Planned test: direct sound output (written 2026-12-15, not started; no date set)

**Question:** can SolidState send music to the sound bar or receiver at the file's own rate, past
Android's 48 kHz 16-bit mixer, and is it worth having? This is not the "passthrough" setting: that
sends Dolby and DTS still packed, and does nothing for music files.

**Known so far (read from the Streamer 2026-12-15, asleep, HDMI connected):** its direct HDMI output
(`hdmi_compressed`) lists stereo at 44.1, 48, 96 and 192 kHz, 16-bit up to 32-bit.

**The catch:** in Android 14's own source (`AudioPolicyManager::openDirectOutput`) an app's plain stereo
sound at 192 kHz or below always goes to the mixer unless direct output was asked for, and an ordinary
app has no plain way to ask. So Media3 alone may change nothing. Step 1 settles this first.

**What to build:** a throwaway app with its own package id, apart from SolidState: a few buttons, the
same short passage at 16/44.1, 24/96 and 24/192, and nothing else. Made and installed like every build here.

**Steps, each one able to end the test:**

1. *Can an app get the direct output at all?* Play each file and read `dumpsys media.audio_flinger` on
   the TV for which output opened and at what rate. Ways to try, in order: a plain track; Media3 with
   high-resolution output on; stereo carried in a 5.1 track with the other channels silent (the rule
   above covers two channels only); the video-sync flag. **If none opens it: stop. The page audio stays.**
2. *Does it arrive?* With the sound bar, or better a receiver that shows the incoming rate, see whether
   the TV or the Dolby stage brings it back to 48 kHz. Try the box straight into the receiver as well,
   if there is one. **If it is always brought down: stop.**
3. *Can you hear it?* The same passage both ways at matched loudness, without knowing which is which,
   ten times. **Fewer than nine right: not worth the work.**
4. *Does it fit the deck?* The needle sounds playing beside it, the remote's volume keys, and going from
   one song to the next without a gap.

**Needs:** a TV free for about half an hour and someone there to listen (steps 2 and 3).
Step 1 needs only the TV, with nobody watching. A tester with a Shield and a USB DAC would be a second
opinion, since that hardware may do better.

**If it passes:** an optional "High-resolution output" setting after launch, off by default, with the
page audio as it is for everyone else. The larger work is feeding the meters and spectrum from the
native player and keeping the needle and the songs in step with it.

LMS and Ampache are also reported to want the plain password
with every request, which SolidState refuses to keep, so they are turned away for now.

Known gaps, for later:

- **Plex is written from its published API only.** Least certain: the converter request for odd
  formats, and paging of the album list. Plex gives no sample rate in its song list, so a very
  high-rate file is played as it is rather than converted.
- **Emby is written from its published API only.** Still guesses: that every address sits under
  `/emby`, the text of the find-on-the-network question, and whether a free Emby server (without
  Emby Premiere) will convert odd formats when asked. Emby has no bit-depth setting for
  conversion, so the server picks it.
- **Plex's address is saved once.** If the server's address changes, Plex has to be connected again.
- **Signing out of Plex** leaves SolidState in the account's device list on plex.tv.
- **MusicBrainz ids:** taken from Subsonic albums when the server has them; not from Plex, where
  the lookup goes by name.
- **A wrong address with no port** now has four addresses to try and can take up to half a minute
  to say so on a network that drops packets silently.

## Phase 4: Discogs (optional for v1)

- Read Discogs' API terms first: credit line, caching limits, app key inside a public app.
- Register the app with Discogs. Use it for pressing details, gallery images and extra facts.
- Optional sign-in in settings (authorise on the phone, type a short code on the TV) for a
  "My records" shelf: the user's Discogs collection matched to their library.
- Coloured vinyl (`vinyl.py`) is low priority; port it only if it comes cheap.

**Done when:** an album shows Discogs gallery images and facts without the user signing in.

## Phase 5: finish for strangers

- Settings: music server, deck style, deck sounds, cache size, credits and licences.
- A way into Settings from the player itself (the dock), not only from the record shelf, where it
  was found by accident on 2026-12-11. Decide once it is clear how much there is to change.
- A friendlier settings page once there is more than one thing to connect: what can be connected
  (Jellyfin, Navidrome, Plex, Discogs), what each is for, and what is connected now.
- First run, and every dead end a stranger can hit: server unreachable, wrong password, empty
  library, album with no cover, no internet.
- Test beyond the Streamer: one cheap stick, one TV with built-in Google TV, the TV emulator.
  If a device can't hold about 30 fps, a lighter drawing mode (no tilt, fewer shadows).
- Friendly message when the TV's WebView is too old.
- Bundle the page's fonts in the app (today it fetches them from Google on every start).
- Drop the phone layout files and other leftovers of the web version from the bundled page.
- Artwork check: no real maker's marks left on the decks, font licences in order, final name,
  icon and banner.
- No analytics and no accounts of our own. It keeps the privacy answers simple.

**Done when:** someone who has never seen it gets from install to a playing record unaided.

**Status (2026-12-12): first slice built (0.5.5-dev, version 41) and tried on an onn 4K Plus.** Settings is a panel over the deck
page (`settings.js`, `settings.css`), so the record keeps playing under it; it opens from a sixth key
on the dock (Settings, after the deck key) and from the shelf's Settings button, and Back or Esc
closes it. In it: the music server as the setup screen words it, with Check for new albums and
Change server or sign out (the setup page, which stops the record); Deck style (Match the record,
or always Seventies, Eighties or Modern, kept in the page's own storage and obeyed before the first
paint); Deck sounds (Off, Quiet, Normal, Loud); Storage (sleeve pictures and converted songs, used
of cap, Small, Normal or Large for half, the usual or double of both caps, and a Clear that has to
be pressed twice), through new `/api/settings` routes that work with no server connected and are not
served through the phone door (`Storage.kt`); About, with the version and where the data, pictures,
built-in parts and fonts come from. On the shelf, Back from a sleeve now goes to the first button at
the top (Search by voice) rather than into the search box, and the TV's keyboard comes up only on OK
in the box. 3 new unit tests (67 in all).

**Tried on the onn 4K Plus (2026-12-12, Android 14, WebView 158), with key presses sent from the
build host (`tv.sh key`) and screenshots.** Fresh install: the setup screen found Jellyfin and
Navidrome, Quick Connect signed in, the shelf filled (136 albums). The six-key dock fits on all
three decks. Settings opens over a playing record, the music carries on, the Play/Pause key still
works, Back returns to the dock's Settings key; Deck style changes the deck at once; the panel
scrolls down through About. Back on the shelf goes sleeve, top row, deck. A record played at 60
frames a second (2,421 frames in 40 s, 0.25% late).

Three faults only a TV could show, all fixed:

- **The shell's "show keyboard" call moved focus off the text box.** `WebView.requestFocus()` on a
  box with no touch screen puts the page's focus on its first button, which shut the keyboard it
  had just opened. The shell now asks for focus only when the WebView has none (`MainActivity`).
  The setup screen's text boxes had the same fault.
- **OK on the search box never reached the page.** The TV keeps OK to itself on a box that can be
  typed in (to show its keyboard), and with `inputmode=none` it then showed nothing. The search box
  is now read-only until OK is pressed on it: arrows pass over it with no keyboard, OK makes it
  typeable and the keyboard comes up, the keyboard's Go key lands on the first result.

- **The keyboard refused to show on the first OK after a page loaded.** Android still held the
  "nothing to type in" connection it made while the box was read-only, and the TV keyboard will not
  show for that ("handling dummy ic is disallowed"). The shell's call now renews the connection
  (`restartInput`) when it is not a typing one, and tries three times over 0.6 s, since the page's
  change takes a moment to reach the WebView.

The setup screen's three text boxes now work like the shelf's search: read-only until OK, so the
arrows pass over them with no keyboard. The keyboard's Done key on the address goes to Connect,
Next on the name goes to the password with the keyboard still up, Done on the password goes to
Sign in (none of them press the button). All tried on the onn.

Not yet tried on any TV: Clear in Storage, a real keyboard typing into a box, and this build on
the Streamer (installed there, not opened).

**Status (2026-12-12, later): the rest of the list built (0.6.0-dev, version 47) and tried on the
onn.** 76 unit tests.

- **Dead ends.** Every failure the service reports now carries a kind and a sentence in plain words
  that names the server (`Trouble.kt`: not answering, sign-in turned down, album gone, other), and
  the page shows it as a notice over the deck with the buttons that help (Try again, Record shelf,
  Settings). A host that does not answer is rested for two minutes rather than asked again for
  every picture (`HostBackoff`). A song that fails mid-record asks the service whether the server
  is still there (`/api/server/check`): if it is not, the record stops and the notice comes up; if
  it is, that one song is passed over, and three bad songs in a row stop the record. The shelf has
  words for an empty library, a first fill still running and a fill that failed, and when the
  server is away it shows the shelf as last seen with a line saying so. The Toasts are gone.
- **Album with no cover.** The service draws a plain sleeve (`Sleeve.kt`, SVG: title and artist on a
  paper colour picked by the album's id). One album in the home library has none, so it was seen
  for real; the artist line was moved up under the title because the story cards cover the foot.
- **WebView too old.** Below Chrome 88 the shell shows a card saying how to update Android System
  WebView instead of a broken page (`WebViewFloor.kt`); both pages carry the same guard in
  old-style script; if no WebView can be made at all, plain text says so. Unit-tested only: the
  onn's WebView cannot be made old.
- **Fonts are in the app** (`assets/web/fonts/`, 15 woff2 files, 471 KB since the old logo font left on 2026-12-15, with `OFL.txt`). Nothing
  is fetched from Google. Seen while at it: Inter's 600 weight had never been asked for, so those
  headings were drawn as a faked bold; they are true 600 now.
- **Web-version leftovers gone**: the phone layout (`phone.js`, `phone.css`), the web manifest and
  the favicons.
- **About** names every outside source (plex.tv and itunes.apple.com added), the built-in parts
  with their versions and licences, and the fonts.

**Tried on the onn (version 46, then 47), with the failures faked inside the page (the page's own
requests answered with the service's error replies), key presses from the build host, and
screenshots.** Server not answering at start: the notice, arrows move between its two buttons and
nowhere else, Try again loads the record once the server answers, the last record is kept.
Sign-in turned down: the notice offers Settings; Back goes to the shelf. Album gone: the shelf
opens with a line saying so and the last record is forgotten. One bad song mid-record: passed
over, the next plays. Server gone mid-record: the record stops with the notice; Try again while
still down keeps the notice, and once back says so and waits for Start. Empty library and first
fill: the words and buttons draw, the arrows reach them and the top row, and the shelf fills by
itself when the fill ends. Shelf as last seen: the line shows above the sleeves. All seven font
families load from the app on all three decks with no request leaving the box. Settings, About
and a record playing and stopping work as before.

Not tried: the too-old card on a real old WebView, the box with no internet at all, Clear in
Storage, the failures against a server that is really switched off (they were faked in the page,
so the service's own replies are covered by unit tests only), and anything on the Streamer
(installed there, not opened).

Left for later on purpose: the "what can be connected" page (waits for Discogs), the lighter
drawing mode (the onn holds 60 frames a second; no slow device to test on yet), final name, icon
and banner.

**Artwork looked over (2026-12-12).** The deck, arm and rack pictures (`s80-*.webp`, `smod-*.webp`)
and the Seventies textures (`c70-*`) carry no maker's name or logo that can be read; the only
lettering is generic ("PITCH ADJ.", "START/STOP", "8-TRACK STEREO", "PRECISION DUAL-MONO
ARCHITECTURE"). The mark on the Eighties
headshell, looked at four times enlarged, is a small pressed shape with nothing that can be read
in it, about three pixels across on a TV; it stays.

**Seventies deck replaced (2026-12-14).** The Seventies deck is now a picture too (`s70-*.webp`). Its
lettering is "DS-87", "STEREO MUSIC SYSTEM", "45", "FRONT" and "OFF / ON / AUTO"; no maker's name or
logo. The drawn console it replaced is still in the code (see `data-s70` in `index.html`).
After the owner's first play (2026-12-14): the centre is the small nib again (the tall post looked wrong as the record landed and flipped), and the gold overarm stays put while the black needle arm turns under it.

**Big libraries (2026-12-15, 0.7.14-dev, version 66).** The shelf used to put every album in the page and
measure every sleeve at each arrow press. Now the TV draws only the rows round the focus (`shelfRows` in
`app.js`) and the arrows count places instead of measuring (`moveShelf` in `tv.js`). Timed on the onn 4K Plus
with made-up lists (the real covers repeated), version 64 against 65 (66 came out the same):

| Albums | Open the shelf | One arrow press | Frames late, Down held |
|---|---|---|---|
| 137 (real) | 252 / 249 ms | 7 / 0.3 ms | 4 of 251 / 6 of 233 |
| 1,000 | 824 / 260 ms | 41 / 7 ms | 100 of 221 / 16 of 237 |
| 3,000 | 2.1 / 0.5 s | 115 / 7 ms | 98 of 148 / 25 of 230 |
| 10,000 | 7.2 / 0.5 s | 373 / 6 ms | 85 of 98 / 21 of 270 |

On a shelf of more than 60 albums there is a jump strip down the right: letters, or decades when sorted by
year. Right from the end of a row goes to it, up and down show each letter's first record, OK or Left goes
there, Back returns to the record it was left from. Tried on the onn with the real 137 albums.

Not measured: filling the list from a real server with thousands of albums, and the app handing that list to
the page after each refresh. A pretend Subsonic server with a big list would show both.

**Swapping the deck while a record plays (2026-12-17).** The record stood still at the first swap, and its deck's
picture came late. Most of it was not the pictures: the graphics driver builds the small programs for a deck's
shadows and gradients the first time it draws them, and the screen waits. Now `warm.js` draws the other two decks
once, out of sight and a piece at a time, after each launch, and has each picture ready before it is needed. The
colours no longer fade from deck to deck, and the control strip and the deck's name follow 0.2 s after the deck.
Longest pause on the onn 4K Plus, screen recorded, five seconds between swaps:

| Swap | Before | After |
|---|---|---|
| Modern to Seventies, first time | 0.7 to 1.2 s, then 0.45 s | under 0.09 s |
| Seventies to Eighties, first time | 0.4 to 0.6 s | under 0.07 s |
| Back to Modern | 0.07 to 0.08 s | usually under 0.1 s, once 0.18 s |
| To a deck seen seconds ago | 0.18 to 0.22 s | 0.08 to 0.15 s |

## Phase 6: Play Store

1. App bundle (AAB) signed through Play App Signing; target the Android version Play requires then.
2. Listing: TV banner, TV screenshots, icon, descriptions, privacy policy page, data-safety form,
   content rating.
3. Internal test track for your own TVs (immediate, doesn't count toward the requirement).
4. Closed test: 12 or more testers opted in for 14 days in a row. Recruit in the Navidrome,
   Jellyfin and self-hosting communities; give them one place to report problems.
5. Apply for production access (Google asks how testing went), pass the Android TV review, release.

**Done when:** it installs from the Play Store on a TV that has never seen it.

**Two ways out (decided 2026-12-13).** Besides Play, every release is an APK on GitHub Releases:
people who run their own music server already sideload, and many prefer it. The permanent links are
`github.com/schaff150/solidstate/releases/latest/download/solidstate.apk` (the newest APK, always
that file name) and `.../releases` (all of them); anything posted about the app carries the first.
The GitHub build looks for a new release when it is opened and offers to install it. Play forbids
an app it distributes from updating itself, and forbids the install permission for an app like
this, so the app is built twice from one source (`channel` flavors in `app/build.gradle`):

- **github**: the update check (`app/src/github`: `Updater.kt`, `UpdaterFetch.kt`,
  `UpdaterAndroid.kt`) and the `REQUEST_INSTALL_PACKAGES` permission.
- **play**: neither. `build.sh` with `AAB=1` builds the bundle and fails if the permission or any
  updater class is in it.

**Status (2026-12-13): built (0.7.6-dev, version 54) and an update installed by the app itself on the onn.**
89 unit tests in the GitHub build, 78 in the Play build.

- **The check.** Each time the app is started, and when it comes back to the front if it last asked an
  hour or more ago (so coming back from Android's own screens does not ask again), and from Check for
  updates in Settings > About. It was once a day until 2026-12-13: a check by hand that morning hid a
  version put up that evening (and for a while a check by hand also held off a fresh start for the hour).
- **While Android installs,** SolidState's card says it will close and to open it again from the home
  screen, with no buttons: it shows for half a second after Install, and a Later there read as a question. It fetches `version.json` from the newest release (version
  code and name, the APK's address, its SHA-256 and size, a line of notes), which `build.sh` writes
  beside the APK; both are attached to the release tagged `v<version name>`. No GitHub API, so no
  rate limit. Only https, only GitHub's hosts, and only a download under this repository's releases
  is accepted. Builds named "dev" check only when asked. A copy installed by Play offers nothing.
- **The notice.** On the deck when the app opens, never over a playing record: "SolidState x is
  ready", the notes, Update now and Later (Back is Later: quiet about that version for a day; a newer
  version speaks up at once).
- **Update now.** If the TV has not yet allowed SolidState to install apps, a card says what Android
  is about to ask and opens that setting. Then the APK is downloaded with a percentage, checked
  against the SHA-256, against the installed app (same app, newer, same signing certificate where
  that can be read) and handed to Android's own installer, which asks the user to confirm. Every
  failure has a sentence and names the releases page.
- **A test build** can be pointed at another server (`SOLIDSTATE_UPDATE_BASE`), and only then may it
  use plain http: how the update was tried before any release existed.
- **iTunes covers are out.** Apple allows its artwork "only to promote store content", beside a
  store badge. The front is now the music server's cover, else the Cover Art Archive's front, else
  the drawn sleeve. Also read: Deezer (approved developers only, no local copies), Last.fm (images
  excluded from its licence), TheAudioDB (free key not for store apps), Wikipedia (its covers are
  non-free, no licence to reuse). Discogs allows it with the user's own token and two credits; that
  stays with Phase 4.
- `README.md` (what it is, the download link, installing with the Downloader app) and `PRIVACY.md`
  (the privacy policy Play asks for; it can be linked from the listing as it stands on GitHub).

**Tried on the onn, against a pretend releases server on the home network.** Check for updates
found the newer build; the notice came up at the next open; arrows, Later and Back work, and Later
held. Then, by the owner with the remote (0.7.4-dev to 0.7.5-dev): Update, the "One step first"
card, the TV's own Install unknown apps list, SolidState turned on there, Back, the download,
Android's install prompt, Install. The box came up as version 53, installed by SolidState itself,
still signed in. A record plays and its sleeve shows a front cover.

- **That list cannot be found from the TV's Settings menus on the onn** (the owner looked): it is
  reached only when an app asks. So the card that opens it is the only way there, and the "no such
  screen" instructions must never send anyone looking for a menu.
- **One thing in the log not yet explained:** on coming back from that list the download started,
  was cut off within a third of a second, and started again 1.7 seconds later, after which all
  went well. The owner did not press Update a second time, so it restarted by itself, and nothing
  in the code is known to do that: only a button or the return from Android's list starts a
  download, and only Later, Cancel or Back cuts one off. Sending keys from the build host (a short
  Back and a held one) did not reproduce it. Since then (version 54) the shell only counts a Back
  whose press began on its own screen, and the updater writes a line to the TV's log at every step
  ("update: ..."). **Left open by the owner on 2026-12-13.** To find it: set Install unknown apps
  back to off for SolidState, run the update with the real remote, and read those lines.
- Unit-tested only: the check at open (tried on the onn with test builds from 2026-12-13), a copy installed by Play, a TV
  with no Install unknown apps screen, the wrong-SHA-256 sentence.

**Store rules checked 2026-12-13.**

- Target API 34 is what Play asks of TV apps today; nothing to change. No native code, so the
  16 KB page rule is met. At target 36 the Back key stops arriving the old way: move
  `MainActivity` to `OnBackInvokedCallback` before raising it.
- Still 12 testers opted in for 14 days in a row for a personal account, TV-only or not.
- **Signing key.** Play signs with a key Google makes unless the app's own key is given to it
  before the first open or production release ("Change key" on the Play app signing page). With
  Google's key, a TV cannot move between the Play and GitHub builds without removing the app; with
  the app's own key it can, and Play will then replace a sideloaded copy with its own build once
  its version code is higher. Decided: the app's own key.
- From 2027 Android will ask that sideloaded apps come from a verified developer. The Play
  Console account can register the package and the GitHub signing key; do it once verified.
- Listing sizes: icon 512 x 512, feature graphic 1024 x 500, TV banner 1280 x 720, at least one
  TV screenshot (1920 x 1080).

## Rough size

Guesses, part-time with an agent doing the coding. Not measured.

| Phase | Work | Calendar |
|---|---|---|
| 0 Prove it | a few sessions | 1 week |
| 1 First server and shelf | moderate | 1 to 2 weeks |
| 2 Vinyl smarts | moderate, mostly porting | 1 to 2 weeks |
| 3 Navidrome, Plex and Emby | moderate | 1 to 2 weeks |
| 4 Discogs | small to moderate | 1 week |
| 5 Finish | moderate, much testing | 2 weeks |
| 6 Play Store | small | 3 to 4 weeks, mostly waiting |

## Main risks

| Risk | What it would look like | Answer |
|---|---|---|
| Slow TVs | Deck stutters on cheap sticks | Test early in Phase 5; lighter drawing mode |
| Page audio on other TVs | Stalls, no seek, odd formats | Phase 0 test; server-side conversion; native player fallback |
| Wrong pressing matched | Sides break in odd places | Running-time cut as the safe default; let the user pick another pressing later |
| Discogs terms | Key in a public app not allowed | Phase 4 is optional; MusicBrainz and Cover Art Archive carry v1 |
| Finding 12 testers | Closed test stalls | Start recruiting during Phase 5; sideloadable build for early testers |
| Plex untested here | Plex users hit bugs first | Marked untested; recruit at least one Plex tester |

## Decisions (2026-12-11)

- **Test server:** Jellyfin first, Navidrome added for Phase 3. No Plex here; outside testers cover it.
- **Open source:** yes, on GitHub under `schaff150`.
- **Where it is built:** on a home server, in a throwaway container (`buildhost/`), so the PC needs no
  Android build tools. Installs on test TVs go through the same server.
- **Name:** SolidState, always with a descriptor: "a record player for your music server".

## Still open

1. **Discogs in v1 or after.** Recommended: after. It is the one phase that depends on someone
   else's terms.

Settled since: the Play build is signed with the app's own key, so a TV can move between the Play and
GitHub builds (2026-12-14); the licence is MIT (2026-12-14).
