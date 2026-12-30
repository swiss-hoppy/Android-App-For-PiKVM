#!/usr/bin/env sh
# build-apk.sh: builds a debug APK of the app with the Gradle that is on PATH.
# Start it in its own folder: sh build-apk.sh
# (A signed release: README.md, "Building the app".)
#
# Copyright (C) 2026 The nas-start contributors
# SPDX-License-Identifier: GPL-3.0-or-later
# Free software without any warranty: you may share and change it under the
# GNU General Public License, version 3 or (at your option) any later version.
# See the file LICENSE or <https://www.gnu.org/licenses/>.
set -eu

if ! command -v gradle >/dev/null 2>&1; then
  echo "Gradle is not installed. Open this folder in Android Studio and use Build > Generate App Bundles or APKs > Generate APKs." >&2
  exit 1
fi

gradle :app:assembleDebug
printf '\nDebug APK: %s\n' "$(pwd)/app/build/outputs/apk/debug/app-debug.apk"
