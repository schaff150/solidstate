# SolidState privacy policy

Last changed: 17 December 2026

SolidState is a music player for Android TV. It has no accounts of its own, no adverts, no
analytics and no tracking. Its makers run no servers and receive nothing from the app.

## What the app keeps, and where

Everything stays on your TV, in the app's own storage:

- The address of your music server and the sign-in token the server gave the app, encrypted with a
  key held by Android. Your password is used once to sign in and is not kept. (Navidrome and other
  Subsonic servers have no such token, so a code made from the password is kept in its place. It
  works for that one server only.)
- The list of your albums, so the shelf opens at once.
- What it has looked up about your albums (sides, facts, pictures), so each is asked for only once.
- Your settings (deck style, sounds, storage size).

Sign out removes the sign-in, the album list and the look-ups. Removing the app removes everything.

## What the app contacts

- **Your own music server** (Navidrome or another Subsonic server, Jellyfin, Emby or Plex), for
  your albums, covers and songs. This traffic stays on your home network unless your server is
  somewhere else.
- **Navidrome's public demo server** (demo.navidrome.org), only if you choose the demo library on the
  setup screen. It then stands in for your own music server: the app asks it for albums, covers and
  songs, using the public demo sign-in.
- **plex.tv**, only if you connect a Plex server, to link the TV to your Plex account. The requests
  carry the TV's model name, a random number made by the app to tell this TV apart, and, once you
  have linked it, the sign-in plex.tv gave.
- **MusicBrainz** (musicbrainz.org), for the sides, credits and first-release year of an album
  when you first open it. The request carries the album's and artist's names, or the album's
  MusicBrainz id.
- **Cover Art Archive** (coverartarchive.org and archive.org), for scans of the sleeve.
- **Wikipedia** (wikipedia.org and wikimedia.org), for the album's and artist's stories. The
  request carries the album's and artist's names.
- **The TV's own speech service** (on most TVs, Google's), only when you press the microphone to
  search by voice. The TV listens and turns your speech into words; SolidState never receives the
  sound. It uses the words to search your album list or work the deck, and does not keep them.
- **GitHub** (github.com), in the version downloaded from GitHub only, each time you open the app
  (and when you come back to it, if an hour has passed), to see
  whether a newer version exists. The version from Google Play does not do this.

Each of these sites and services sees your internet address, as any site you visit does, and the
sites are told the app's name and version. SolidState sends none of the public ones your name, your
music server's sign-in, or a list of your library. What they do with the requests is covered by
their own privacy policies.

## Setting up from a phone

While the setup screen is showing, the TV offers a small page on your home network so that a phone
can type the server's address and sign-in. The page comes from the TV and talks only to the TV. It
is closed when the setup screen is not in front.

## Children

The app is not directed at children.

## Changes and questions

Changes to this policy appear in this file. Questions: open an issue at
github.com/schaff150/solidstate/issues.
