#!/usr/bin/env bash
# Prepare a Linux (Ubuntu/Debian) machine to build the APK with the same
# toolchain as the GitHub Actions workflow. Idempotent: re-running skips
# whatever is already installed.
#
#   tools/setup_android_build.sh          # install everything
#   tools/build_apk.sh                    # then build bin/*.apk
#
# Locations (override with env vars):
#   ANDROID_HOME   Android SDK + NDK        (default: ~/android-sdk)
#   P4A_DIR        patched python-for-android (default: ~/p4a)
#   TDM_VENV       buildozer virtualenv     (default: ~/.venv-buildozer)
set -euo pipefail

REPO="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ANDROID_HOME="${ANDROID_HOME:-$HOME/android-sdk}"
P4A_DIR="${P4A_DIR:-$HOME/p4a}"
TDM_VENV="${TDM_VENV:-$HOME/.venv-buildozer}"
# Keep these in sync with buildozer.spec and .github/workflows/build-android.yml
P4A_REF="v2026.05.09"
NDK_VERSION="25.1.8937393"   # buildozer.spec: android.ndk = 25b
API_LEVEL="34"
BUILD_TOOLS="34.0.0"
CMDLINE_TOOLS_ZIP="commandlinetools-linux-11076708_latest.zip"

SUDO=""
if [ "$(id -u)" -ne 0 ]; then SUDO="sudo"; fi

echo "==> System packages"
PKGS=(openjdk-17-jdk-headless build-essential git zip unzip pkg-config autoconf automake
      libtool libltdl-dev cmake ninja-build libffi-dev libssl-dev zlib1g-dev python3-venv python3-dev)
MISSING=()
for p in "${PKGS[@]}"; do dpkg -s "$p" >/dev/null 2>&1 || MISSING+=("$p"); done
if [ "${#MISSING[@]}" -gt 0 ]; then
  $SUDO apt-get update -qq
  DEBIAN_FRONTEND=noninteractive $SUDO apt-get install -y -qq --no-install-recommends "${MISSING[@]}"
fi

echo "==> Android SDK in $ANDROID_HOME"
if [ ! -x "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" ]; then
  mkdir -p "$ANDROID_HOME/cmdline-tools"
  tmp="$(mktemp -d)"
  curl -fsSL "https://dl.google.com/android/repository/$CMDLINE_TOOLS_ZIP" -o "$tmp/tools.zip"
  unzip -q "$tmp/tools.zip" -d "$tmp"
  rm -rf "$ANDROID_HOME/cmdline-tools/latest"
  mv "$tmp/cmdline-tools" "$ANDROID_HOME/cmdline-tools/latest"
  rm -rf "$tmp"
fi
SDKMANAGER="$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager"
yes 2>/dev/null | "$SDKMANAGER" --sdk_root="$ANDROID_HOME" --licenses >/dev/null || true
"$SDKMANAGER" --sdk_root="$ANDROID_HOME" --install \
  "platform-tools" "platforms;android-$API_LEVEL" "build-tools;$BUILD_TOOLS" "ndk;$NDK_VERSION" \
  | grep -v "^\[=*" || true
# Buildozer still looks for the legacy tools/bin/sdkmanager location
mkdir -p "$ANDROID_HOME/tools/bin"
ln -sf "$SDKMANAGER" "$ANDROID_HOME/tools/bin/sdkmanager"
ln -sf "$ANDROID_HOME/cmdline-tools/latest/bin/avdmanager" "$ANDROID_HOME/tools/bin/avdmanager"

echo "==> python-for-android $P4A_REF in $P4A_DIR"
if [ ! -d "$P4A_DIR/.git" ]; then
  git clone -q --depth=1 --branch "$P4A_REF" https://github.com/kivy/python-for-android.git "$P4A_DIR"
fi
python3 "$REPO/ci/patch_p4a.py" "$P4A_DIR"

echo "==> Buildozer virtualenv in $TDM_VENV"
if [ ! -x "$TDM_VENV/bin/buildozer" ]; then
  python3 -m venv "$TDM_VENV"
  "$TDM_VENV/bin/pip" install -q --upgrade pip setuptools wheel
  "$TDM_VENV/bin/pip" install -q "buildozer>=1.5.0" "cython==0.29.37"
fi

echo
echo "Done. Build the APK with: tools/build_apk.sh"
