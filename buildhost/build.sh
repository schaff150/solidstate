#!/bin/bash
# Run the unit tests and build the SolidState APK on the build host, in a throwaway container. Nothing is installed on
# the host itself. Run it on the build host:
#   bash buildhost/build.sh <source dir> [version code] [version name]
# The version code is the GitHub build's; the Play build gets the next one up, so go up by two each release.
# Everything it keeps lives under $SOLIDSTATE_BUILD: the signing keystore and its password
# (never in git), the Gradle download cache, and out/.
# Capped at 6 CPUs / 4 GB so the host's other services keep their headroom.
#
# It builds the GitHub build (the one that updates itself) to out/solidstate.apk, and writes out/version.json
# for it: the small file attached to each GitHub release that the app reads to learn of a new version.
# Attach both to the release tagged v<version name>; the APK is always called solidstate.apk.
#   NOTES="One or two plain sentences."     the release notes the app shows (empty if unset)
#   AAB=1                                     also build the Play build to out/solidstate-play.aab, and fail if it
#                                             asks for the install permission, carries any of the updater, or is not for TVs only
#   SOLIDSTATE_UPDATE_BASE=http://host:port   a test build that checks that server instead of GitHub (plain http allowed)
set -euo pipefail
SRC=$(cd "${1:?source dir}" && pwd); VC=${2:-1}; VN=${3:-0.1.0-dev}
B=${SOLIDSTATE_BUILD:-/mnt/cache/appdata/solidstate/build}
mkdir -p "$B/keystore" "$B/gradle-cache" "$B/out"
docker build -q -t solidstate-builder:1 -f "$SRC/buildhost/Dockerfile.build" "$SRC/buildhost" >/dev/null
if [ ! -f "$B/keystore/solidstate.jks" ]; then
  umask 077
  head -c 24 /dev/urandom | base64 | tr -dc 'A-Za-z0-9' > "$B/keystore/pass"
  docker run --rm -v "$B/keystore:/ks" solidstate-builder:1 keytool -genkeypair -keystore /ks/solidstate.jks \
    -storepass "$(cat "$B/keystore/pass")" -keypass "$(cat "$B/keystore/pass")" -alias solidstate -keyalg RSA -keysize 2048 \
    -validity 10000 -dname "CN=SolidState" >/dev/null 2>&1
fi
chmod 600 "$B/keystore/"*
rm -f "$B/out/solidstate.apk" "$B/out/version.json" "$B/out/solidstate-play.aab"

# Inside the container. The Play build's checks: its merged manifest must not ask for REQUEST_INSTALL_PACKAGES,
# and its code (the dex files in the bundle) must name no class of the updater, all of which are called Updater*.
# The same checks must find both in the GitHub build, so a check that looks in the wrong place cannot pass.
STEPS='set -euo pipefail
gradle --no-daemon -q testGithubReleaseUnitTest assembleGithubRelease
cp app/build/outputs/apk/github/release/app-github-release.apk /out/solidstate.apk
if [ -n "${AAB:-}" ]; then
  gradle --no-daemon -q testPlayReleaseUnitTest bundlePlayRelease
  cp app/build/outputs/bundle/playRelease/app-play-release.aab /out/solidstate-play.aab
  manifests() { find app/build/intermediates -path "*merged_manifest*" -path "*$1*" -name AndroidManifest.xml; }
  [ -n "$(manifests playRelease)" ] && [ -n "$(manifests githubRelease)" ] || { echo "no merged manifests found to check"; exit 1; }
  if grep -l REQUEST_INSTALL_PACKAGES $(manifests playRelease); then echo "FAIL: the Play build asks for REQUEST_INSTALL_PACKAGES"; exit 1; fi
  grep -q REQUEST_INSTALL_PACKAGES $(manifests githubRelease) || { echo "the manifest check found nothing in the GitHub build either"; exit 1; }
  tvonly() { tr "\n" " " < "$1" | grep -E "android.software.leanback\"[^>]*required=\"true\"" >/dev/null; }
  for m in $(manifests playRelease); do tvonly "$m" || { echo "FAIL: the Play build is not for TVs only"; exit 1; }; done
  for m in $(manifests githubRelease); do if tvonly "$m"; then echo "the TV-only check passes the GitHub build too"; exit 1; fi; done
  for m in $(manifests playRelease); do grep -q "android:versionCode=\"$((SOLIDSTATE_VERSION_CODE + 1))\"" "$m" || { echo "FAIL: the Play build'"'"'s version code is not one above the GitHub build'"'"'s"; exit 1; }; done
  play=$(unzip -p /out/solidstate-play.aab "base/dex/*.dex" | grep -ac "schaff150/solidstate/Updater" || true)
  github=$(unzip -p /out/solidstate.apk "classes*.dex" | grep -ac "schaff150/solidstate/Updater" || true)
  [ "$github" -gt 0 ] || { echo "the class check found no updater in the GitHub build either"; exit 1; }
  if [ "$play" -ne 0 ]; then echo "FAIL: the Play build carries updater classes"; exit 1; fi
  echo "Play build checked: TVs only, no install permission, no updater classes (the GitHub build has both)"
fi'
docker run --rm --cpus=6 --memory=4g -v "$SRC:/src" -v "$B/gradle-cache:/root/.gradle" -v "$B/keystore:/ks:ro" -v "$B/out:/out" \
  -e SOLIDSTATE_KEYSTORE=/ks/solidstate.jks -e SOLIDSTATE_KEYSTORE_PASS="$(cat "$B/keystore/pass")" \
  -e SOLIDSTATE_VERSION_CODE="$VC" -e SOLIDSTATE_VERSION_NAME="$VN" -e SOLIDSTATE_UPDATE_BASE="${SOLIDSTATE_UPDATE_BASE:-}" \
  -e AAB="${AAB:-}" solidstate-builder:1 bash -c "$STEPS"

# version.json for the APK just built. The repository's address is read from app/build.gradle (its one place),
# unless this is a test build pointed elsewhere.
BASE=${SOLIDSTATE_UPDATE_BASE:-$(sed -n 's/^def updateHome = "\(.*\)"$/\1/p' "$SRC/app/build.gradle")}
BASE=${BASE%/}
[ -n "$BASE" ] || { echo "no repository address in app/build.gradle"; exit 1; }
esc() { printf '%s' "$1" | tr '\n\r\t' '   ' | sed 's/\\/\\\\/g; s/"/\\"/g'; }
SHA=$(sha256sum "$B/out/solidstate.apk" | cut -d' ' -f1)
SIZE=$(stat -c %s "$B/out/solidstate.apk")
printf '{"versionCode": %d, "versionName": "%s", "url": "%s", "sha256": "%s", "size": %d, "notes": "%s"}\n' \
  "$VC" "$(esc "$VN")" "$(esc "$BASE/releases/download/v$VN/solidstate.apk")" "$SHA" "$SIZE" "$(esc "${NOTES:-}")" > "$B/out/version.json"
ls -l "$B/out/solidstate.apk" "$B/out/version.json" $( [ -f "$B/out/solidstate-play.aab" ] && echo "$B/out/solidstate-play.aab" )
echo "$SHA  $B/out/solidstate.apk"
cat "$B/out/version.json"
