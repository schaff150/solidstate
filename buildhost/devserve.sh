#!/bin/bash
# Run the app's real in-app service on the build host for a while, so the deck page can be tried
# in a desktop browser with no TV involved. Run on the build host:
#   bash buildhost/devserve.sh <source dir> [minutes]
# It listens on the host's own 127.0.0.1:38787 only. Reach it from the PC with a tunnel:
#   ssh -N -L 38787:127.0.0.1:38787 <build host>      then open http://localhost:38787/
# Also runs the plain unit tests first. Stop early with: docker rm -f solidstate-dev
# With dev.properties beside the source it starts signed in to that server; without it (or with
# FRESH=1) it starts at the setup screen. CONVERT=1 has the music server convert every song.
# The setup-from-a-phone page is served on this host's home-network address (LAN=<ip> to choose it).
set -euo pipefail
SRC=$(cd "${1:?source dir}" && pwd); MIN=${2:-20}
B=${SOLIDSTATE_BUILD:-/mnt/cache/appdata/solidstate/build}
docker rm -f solidstate-dev >/dev/null 2>&1 || true
docker run --rm --name solidstate-dev --network host --cpus=4 --memory=4g \
  -v "$SRC:/src" -v "$B/gradle-cache:/root/.gradle" -e SOLIDSTATE_DEV_MINUTES="$MIN" -e SOLIDSTATE_DEV_FRESH="${FRESH:-}" \
  -e SOLIDSTATE_DEV_CONVERT="${CONVERT:-}" -e SOLIDSTATE_DEV_LAN="${LAN:-}" \
  solidstate-builder:1 bash -c 'gradle --no-daemon -q :app:testGithubReleaseUnitTest --rerun' 2>&1
