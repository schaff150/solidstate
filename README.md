# SolidState

A record player for Android TV and Google TV. It plays albums from your own music server on an
animated turntable: real LP sides, a flip between them, sleeve art, and the story of the record.

Works with Navidrome (and other Subsonic servers such as Gonic and Airsonic), Jellyfin, Emby and
Plex. Nothing to install on the server: enter its address on the TV, or from your phone with the QR
code the TV shows.

Free, no adverts, no tracking, no account of ours.

https://github.com/user-attachments/assets/1bb837b4-81ff-4067-bb15-0a8d1d07fcb1

![A record playing on the seventies deck](graphics/screenshots/seventies_playing.jpg)

| | |
|:---:|:---:|
| ![The record shelf](graphics/screenshots/shelf.jpg) | ![A record coming out of its sleeve](graphics/screenshots/out_of_the_sleeve.jpg) |
| The record shelf | Out of the sleeve |
| ![The eighties deck](graphics/screenshots/eighties_playing.jpg) | ![The modern deck](graphics/screenshots/modern_playing.jpg) |
| The eighties deck | The modern deck |
| ![Flipping the record](graphics/screenshots/flipping_the_record.jpg) | ![The controls from the remote](graphics/screenshots/remote_controls.jpg) |
| Flipping to side two | The controls, from the remote |

## Download

**[Download the latest APK](https://github.com/schaff150/solidstate/releases/latest/download/solidstate.apk)**

That link always gives the newest release. Every release, with its notes, is on the
[releases page](https://github.com/schaff150/solidstate/releases).

### Putting it on the TV

1. On the TV, install the **Downloader** app from the Play Store.
2. In Downloader, enter this address:
   `github.com/schaff150/solidstate/releases/latest/download/solidstate.apk`
3. When the TV asks, allow Downloader to install unknown apps, then choose Install.

Any other way of installing an APK works too (`adb install`, a USB stick with a file manager).

### Updates

The app looks for a new release when you open it, and offers it with an **Update now**
button. The first time, the TV asks you to allow SolidState to install unknown apps. You can also
check by hand in Settings > About.

It asks GitHub for one small file to do this, and nothing else.

## What it needs

- Android TV or Google TV, Android 8 or newer, with a reasonably current Android System WebView
  (Chrome 88 or newer).
- A music server on your home network. No server? **Try the demo library** on the setup screen plays
  about 50 albums from Navidrome's public demo server.

Plex and Emby support is written from their published APIs and has not yet been tried on a real
server. Reports are welcome.

## Problems and ideas

Open an [issue](https://github.com/schaff150/solidstate/issues). Say which TV or box, which music
server, and what you saw.

## Privacy

See [PRIVACY.md](PRIVACY.md). In short: the app talks to your music server and to a few public
reference sites for album facts and sleeve scans, and keeps everything on the TV.

## Building it

The app is a Kotlin shell around a bundled web page, with a small service inside the app that
stands between the page and your music server. [PLAN.md](PLAN.md) explains how it fits together.

`buildhost/build.sh` runs the unit tests and builds the APK in a throwaway Docker container (JDK 17,
Android SDK 34, Gradle), so nothing has to be installed on the machine itself. With Android Studio,
open the folder and build the `githubRelease` variant.

## Licence

SolidState is under the [MIT licence](LICENSE). The parts it is built with keep their own: NanoHTTPD
(BSD 3-Clause), ZXing and the Kotlin standard library (Apache 2.0), both texts in
[app/src/main/assets/licences](app/src/main/assets/licences), and the fonts (SIL Open Font License 1.1, in
[OFL.txt](app/src/main/assets/web/fonts/OFL.txt)).
