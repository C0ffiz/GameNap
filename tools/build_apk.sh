#!/usr/bin/env bash
# Build the debug APK locally (after tools/setup_android_build.sh).
# The APK is written to bin/. buildozer.spec is not modified: the SDK/NDK/p4a
# paths are passed through buildozer's APP_* environment overrides.
set -euo pipefail

REPO="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ANDROID_HOME="${ANDROID_HOME:-$HOME/android-sdk}"
P4A_DIR="${P4A_DIR:-$HOME/p4a}"
TDM_VENV="${TDM_VENV:-$HOME/.venv-buildozer}"
NDK_VERSION="25.1.8937393"

export ANDROID_HOME ANDROID_SDK_ROOT="$ANDROID_HOME"
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/$NDK_VERSION"
if [ -d /usr/lib/jvm/java-17-openjdk-amd64 ]; then
  export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64
  export PATH="$JAVA_HOME/bin:$PATH"
fi
# buildozer reads [app] keys from APP_<KEY> env vars (dots become underscores)
export APP_ANDROID_SDK_PATH="$ANDROID_HOME"
export APP_ANDROID_NDK_PATH="$ANDROID_NDK_HOME"
export APP_P4A_SOURCE_DIR="$P4A_DIR"
export APP_ANDROID_SKIP_UPDATE=True

# Restricted networks: sources pre-fetched with tools/fetch_p4a_sources.sh
P4A_SOURCES_ENV="${P4A_SOURCES:-$HOME/p4a-sources}/p4a-sources.env"
if [ -f "$P4A_SOURCES_ENV" ]; then
  echo "Using pre-fetched recipe sources from $P4A_SOURCES_ENV"
  # shellcheck disable=SC1090
  source "$P4A_SOURCES_ENV"
  if [ -n "${TDM_KIVYMD_SRC:-}" ]; then
    reqs="$(grep -E '^requirements *=' "$REPO/buildozer.spec" | sed -E 's/^requirements *= *//')"
    export APP_REQUIREMENTS="$(echo "$reqs" | sed -E "s#https://github.com/kivymd/KivyMD/archive/[^,]*#$TDM_KIVYMD_SRC#")"
  fi
fi

cd "$REPO"
# shellcheck disable=SC1091
source "$TDM_VENV/bin/activate"
yes | buildozer -v android debug 2>&1 | tee buildozer_output.log
ls -la bin/*.apk
