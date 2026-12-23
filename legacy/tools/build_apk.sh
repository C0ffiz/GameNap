#!/usr/bin/env bash
# Build the APK locally (after tools/setup_android_build.sh).
#
#   tools/build_apk.sh                       # debug APK with every ABI in buildozer.spec
#   ARCH=arm64-v8a tools/build_apk.sh release
#   ARCH=armeabi-v7a tools/build_apk.sh release
#
# Output: dist/TwitchDropsMiner-<version>-<abi>.apk (release) or
#         dist/TwitchDropsMiner-<version>-debug.apk (debug).
#
# Release signing: set P4A_RELEASE_KEYSTORE, P4A_RELEASE_KEYSTORE_PASSWD,
# P4A_RELEASE_KEYALIAS and P4A_RELEASE_KEYALIAS_PASSWD to sign with your key
# (keep the keystore safe: Android only installs updates signed with the same key).
# Without them the release APK is signed with the local debug key.
#
# buildozer.spec is not modified: the SDK/NDK/p4a paths and the ABI go through
# buildozer's APP_<KEY> environment overrides.
set -euo pipefail

MODE="${1:-debug}"
case "$MODE" in debug|release) ;; *) echo "usage: $0 [debug|release]" >&2; exit 2 ;; esac

REPO="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ANDROID_HOME="${ANDROID_HOME:-$HOME/android-sdk}"
P4A_DIR="${P4A_DIR:-$HOME/p4a}"
TDM_VENV="${TDM_VENV:-$HOME/.venv-buildozer}"
NDK_VERSION="28.2.13676358"  # buildozer.spec: android.ndk = 28c
BUILD_TOOLS="34.0.0"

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
# chardet (pulled in by Kivy) only ships mypyc wheels compiled for the build host:
# build it from source as pure Python instead (its sdist default).
export PIP_NO_BINARY="chardet"
if [ -n "${ARCH:-}" ]; then
  export APP_ANDROID_ARCHS="$ARCH"
fi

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
VERSION="$(grep -E '^version *=' buildozer.spec | sed -E 's/^version *= *//')"
ABI_LABEL="${ARCH:-$(grep -E '^android.archs *=' buildozer.spec | sed -E 's/^android.archs *= *//; s/ //g; s/,/+/g')}"
mkdir -p dist bin
# shellcheck disable=SC1091
source "$TDM_VENV/bin/activate"
started="$(date +%s)"
{ yes || true; } | buildozer -v android "$MODE" 2>&1 | tee "buildozer_${MODE}_${ABI_LABEL}.log"

# newest APK produced by this run
apk="$(find bin -maxdepth 1 -name '*.apk' -newermt "@$started" -printf '%T@ %p\n' | sort -n | tail -1 | cut -d' ' -f2-)"
if [ -z "$apk" ]; then
  echo "No APK produced" >&2
  exit 1
fi

if [ "$MODE" = "debug" ]; then
  out="dist/TwitchDropsMiner-${VERSION}-debug.apk"
  cp "$apk" "$out"
else
  out="dist/TwitchDropsMiner-${VERSION}-${ABI_LABEL}.apk"
  case "$apk" in
    *unsigned*)
      # no release keystore configured: sign with the debug key so the APK installs
      APKSIGNER="$ANDROID_HOME/build-tools/$BUILD_TOOLS/apksigner"
      ZIPALIGN="$ANDROID_HOME/build-tools/$BUILD_TOOLS/zipalign"
      KS="$HOME/.android/debug.keystore"
      if [ ! -f "$KS" ]; then
        mkdir -p "$HOME/.android"
        keytool -genkeypair -keystore "$KS" -storepass android -keypass android -alias androiddebugkey \
          -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Android Debug,O=Android,C=US" >/dev/null
      fi
      echo "WARNING: no release keystore (P4A_RELEASE_KEYSTORE): signing with the debug key"
      "$ZIPALIGN" -f -p 16 "$apk" "$out.aligned"
      "$APKSIGNER" sign --ks "$KS" --ks-pass pass:android --key-pass pass:android \
        --ks-key-alias androiddebugkey --out "$out" "$out.aligned"
      rm -f "$out.aligned" "$out.idsig"
      ;;
    *) cp "$apk" "$out" ;;
  esac
fi
echo "APK: $REPO/$out"
ls -la "$out"
