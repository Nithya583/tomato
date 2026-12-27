#!/bin/sh
set -eu

BASE_DIR="$(cd "$(dirname "$0")" && pwd)"
PROPS_FILE="$BASE_DIR/.mvn/wrapper/maven-wrapper.properties"
DIST_URL="$(grep '^distributionUrl=' "$PROPS_FILE" | cut -d'=' -f2- | tr -d '\r')"
ZIP_NAME="$(basename "$DIST_URL")"
MAVEN_DIR_NAME="${ZIP_NAME%-bin.zip}"
CACHE_ROOT="${HOME}/.m2/wrapper/dists"
MAVEN_HOME="${CACHE_ROOT}/${MAVEN_DIR_NAME}"
MVN_BIN="${MAVEN_HOME}/bin/mvn"

if [ ! -x "$MVN_BIN" ]; then
  mkdir -p "$CACHE_ROOT"
  ZIP_PATH="${CACHE_ROOT}/${ZIP_NAME}"
  echo "Downloading Apache Maven from $DIST_URL ..."
  if command -v curl >/dev/null 2>&1; then
    curl -fsSL "$DIST_URL" -o "$ZIP_PATH"
  elif command -v wget >/dev/null 2>&1; then
    wget -qO "$ZIP_PATH" "$DIST_URL"
  else
    echo "Error: curl or wget is required to download Maven." >&2
    exit 1
  fi
  unzip -q -o "$ZIP_PATH" -d "$CACHE_ROOT"
  rm -f "$ZIP_PATH"
fi

exec "$MVN_BIN" "$@"
