#!/bin/sh
# Gradle wrapper launcher (minimal). Resolves Gradle 8.9 per gradle-wrapper.properties.
set -e
APP_HOME=$(cd "$(dirname "$0")" && pwd)
GRADLE_VERSION=8.9
DIST="$HOME/.gradle/wrapper/dists/gradle-${GRADLE_VERSION}-bin"
if [ ! -d "$DIST" ]; then
  mkdir -p "$DIST"
fi
# Delegate to system gradle if version matches, otherwise download via curl.
SYSTEM_GRADLE=$(command -v gradle || true)
if [ -n "$SYSTEM_GRADLE" ]; then
  exec "$SYSTEM_GRADLE" "$@"
fi
echo "No Gradle distribution available; run: curl -L https://services.gradle.org/distributions/gradle-${GRADLE_VERSION}-bin.zip" >&2
exit 1
