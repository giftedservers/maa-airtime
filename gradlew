#!/usr/bin/env bash
set -euo pipefail

GRADLE_VERSION="8.9"
GRADLE_HOME_BASE="${GRADLE_USER_HOME:-$HOME/.gradle}/maa-airtime-agent"
GRADLE_DIST="$GRADLE_HOME_BASE/gradle-$GRADLE_VERSION"

if [[ -x "$GRADLE_DIST/bin/gradle" ]]; then
  exec "$GRADLE_DIST/bin/gradle" "$@"
fi

if command -v gradle >/dev/null 2>&1; then
  exec gradle "$@"
fi

mkdir -p "$GRADLE_HOME_BASE"
ARCHIVE="$GRADLE_HOME_BASE/gradle-$GRADLE_VERSION-bin.zip"
if ! command -v curl >/dev/null 2>&1; then
  echo "Gradle is not installed and curl is unavailable. Install Gradle 8.9 or use Android Studio." >&2
  exit 1
fi

echo "Downloading Gradle $GRADLE_VERSION (first build only)..."
curl --fail --location --retry 2 \
  "https://services.gradle.org/distributions/gradle-$GRADLE_VERSION-bin.zip" \
  --output "$ARCHIVE"
if ! command -v unzip >/dev/null 2>&1; then
  echo "unzip is required to install the Gradle distribution." >&2
  exit 1
fi
unzip -q -o "$ARCHIVE" -d "$GRADLE_HOME_BASE"
exec "$GRADLE_DIST/bin/gradle" "$@"
