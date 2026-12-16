#!/bin/bash
# From the development PC: copy this source tree to the build host and build it there.
#   bash buildhost/push.sh [version code] [version name]
# Where the build host is comes from buildhost/local.env (git-ignored; see local.env.example).
# NOTES, AAB and SOLIDSTATE_UPDATE_BASE are passed on to build.sh (see there).
set -euo pipefail
cd "$(dirname "$0")/.."
. buildhost/local.env
: "${BUILD_HOST:?set BUILD_HOST in buildhost/local.env}" "${BUILD_DIR:?set BUILD_DIR in buildhost/local.env}"
# dev.properties (git-ignored) travels with the source for buildhost/devserve.sh only; it is never built into the app.
tar --exclude=.git --exclude=.gradle --exclude=build --exclude=app/build --exclude=buildhost/local.env -czf - . \
  | ssh "$BUILD_HOST" "rm -rf '$BUILD_DIR/src' && mkdir -p '$BUILD_DIR/src' && tar -xzf - -C '$BUILD_DIR/src'"
pass=$(printf 'NOTES=%q AAB=%q SOLIDSTATE_UPDATE_BASE=%q' "${NOTES:-}" "${AAB:-}" "${SOLIDSTATE_UPDATE_BASE:-}")
ssh "$BUILD_HOST" "$pass SOLIDSTATE_BUILD='$BUILD_DIR' bash '$BUILD_DIR/src/buildhost/build.sh' '$BUILD_DIR/src' ${1:-1} ${2:-0.1.0-dev}"
