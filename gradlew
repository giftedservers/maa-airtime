#!/usr/bin/env bash
set -euo pipefail

GRADLE_VERSION="8.13"
EXPECTED_SHA256="20f1b1176237254a6fc204d8434196fa11a4cfb387567519c61556e8710aed78"
GRADLE_HOME_BASE="${GRADLE_USER_HOME:-$HOME/.gradle}/maa-airtime-agent"
GRADLE_DIST="$GRADLE_HOME_BASE/gradle-$GRADLE_VERSION"
ARCHIVE="$GRADLE_HOME_BASE/gradle-$GRADLE_VERSION-bin.zip"
URL="https://services.gradle.org/distributions/gradle-$GRADLE_VERSION-bin.zip"

sha256_file() {
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$1" | awk '{print $1}'
  elif command -v shasum >/dev/null 2>&1; then
    shasum -a 256 "$1" | awk '{print $1}'
  elif command -v openssl >/dev/null 2>&1; then
    openssl dgst -sha256 "$1" | awk '{print $NF}'
  else
    echo "A SHA-256 utility (sha256sum, shasum, or openssl) is required." >&2
    return 1
  fi
}

verify_archive() {
  local actual
  actual="$(sha256_file "$ARCHIVE")"
  if [[ "$actual" != "$EXPECTED_SHA256" ]]; then
    echo "Gradle $GRADLE_VERSION checksum mismatch; refusing to execute the distribution." >&2
    echo "Expected: $EXPECTED_SHA256" >&2
    echo "Actual:   $actual" >&2
    return 1
  fi
}

if [[ -f "$ARCHIVE" ]]; then
  if ! verify_archive; then
    rm -f "$ARCHIVE"
    rm -rf "$GRADLE_DIST"
  fi
elif [[ -d "$GRADLE_DIST" ]]; then
  # Do not trust an extracted cache if its verified source archive is missing.
  rm -rf "$GRADLE_DIST"
fi

if [[ ! -f "$ARCHIVE" ]]; then
  mkdir -p "$GRADLE_HOME_BASE"
  if ! command -v curl >/dev/null 2>&1; then
    echo "curl is required to download the verified Gradle $GRADLE_VERSION distribution." >&2
    exit 1
  fi

  echo "Downloading Gradle $GRADLE_VERSION..."
  curl --proto '=https' --tlsv1.2 --fail --location --retry 2 \
    "$URL" --output "$ARCHIVE"
  verify_archive || {
    rm -f "$ARCHIVE"
    exit 1
  }
fi

if [[ ! -x "$GRADLE_DIST/bin/gradle" ]]; then
  if ! command -v unzip >/dev/null 2>&1; then
    echo "unzip is required to install the verified Gradle distribution." >&2
    exit 1
  fi
  unzip -q -o "$ARCHIVE" -d "$GRADLE_HOME_BASE"
fi

exec "$GRADLE_DIST/bin/gradle" "$@"
