#!/usr/bin/env bash
# One-command fix/verify loop (target: a few minutes per iteration).
#
#   tools/dev_cycle.sh                 # tests + UI preview (170-campaign stress) + arm64 release APK
#   tools/dev_cycle.sh test            # tests + UI preview only (no APK)
#   ARCH=armeabi-v7a tools/dev_cycle.sh
#   ARCHS="arm64-v8a armeabi-v7a" tools/dev_cycle.sh
#   LIVE=1 tools/dev_cycle.sh test     # also run the engine against the real Twitch API for 2 min
#
# Steps:
#  1. offline tests (tests/) with the APK's Python/aiohttp versions ($TDM_VENV_TEST)
#  2. UI preview: every screen rendered with sample data + 166 extra campaigns;
#     prints the Inventory render time and saves screenshots in .tdm-dev/preview/
#  3. (LIVE=1) tools/headless.py --proxy-token for 2 minutes, see CLAUDE.md
#  4. incremental APK build(s) with tools/build_apk.sh, then sanity checks
#     (ABI of every native module, manifest service, signer)
# APKs are signed with $P4A_RELEASE_KEYSTORE... when set (see tools/build_apk.sh).
set -euo pipefail

REPO="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$REPO"
WHAT="${1:-all}"
PY_TEST="${TDM_VENV_TEST:-$HOME/.venv-tdm}/bin/python"
PY_UI="${TDM_VENV_UI:-$HOME/.venv-tdm-ui}/bin/python"
ARCHS="${ARCHS:-${ARCH:-arm64-v8a}}"
BT="${ANDROID_HOME:-$HOME/android-sdk}/build-tools/34.0.0"
t0=$(date +%s)
step() { echo; echo "==> [$(( $(date +%s) - t0 ))s] $*"; }

step "tests"
"$PY_TEST" -m pytest tests -q -p no:cacheprovider

step "UI preview (sample data + 166 extra campaigns)"
rm -rf .tdm-dev/preview
TDM_PREVIEW_CAMPAIGNS=166 timeout 300 xvfb-run -a -s "-screen 0 1280x2000x24" \
  "$PY_UI" tools/ui_preview.py .tdm-dev/preview > .tdm-dev/preview.log 2>&1 || true
grep -E "inventory render" .tdm-dev/preview.log || true
shots=$(ls .tdm-dev/preview/*.png 2>/dev/null | wc -l)
echo "screenshots: $shots/7 in .tdm-dev/preview (log: .tdm-dev/preview.log)"
# image downloads and the desktop clipboard fail in the sandbox: only app errors count
if [ "$shots" -lt 7 ] || grep -E "^(\w+Error|Exception)" .tdm-dev/preview.log | grep -vqE "URLError|OSError|FileNotFoundError"; then
  grep -B5 -E "^(\w+Error|Exception)" .tdm-dev/preview.log | tail -30
  exit 1
fi

if [ "${LIVE:-0}" = "1" ]; then
  step "live engine (2 min, token injected by the network proxy)"
  timeout 180 "$PY_TEST" tools/headless.py --proxy-token --minutes 2 2>&1 \
    | grep -E "\[status\]|\[inventory\]|\[channels\]|\[drop\]|ERROR|Traceback" | uniq | tail -25 || true
fi

[ "$WHAT" = "test" ] && { step "done"; exit 0; }

for arch in $ARCHS; do
  step "APK release $arch"
  ARCH="$arch" bash tools/build_apk.sh release > "buildozer_release_$arch.log" 2>&1 \
    || { tail -40 "buildozer_release_$arch.log"; exit 1; }
  apk="$(ls -t dist/*-"$arch".apk | head -1)"
  step "checks $apk"
  tmp="$(mktemp -d)"
  unzip -q "$apk" 'lib/*' -d "$tmp"
  mkdir "$tmp/b" && tar xzf "$tmp/lib/$arch/libpybundle.so" -C "$tmp/b"
  want=$([ "$arch" = "arm64-v8a" ] && echo AArch64 || echo "ARM$")
  bad=$(find "$tmp/b" -name '*.so' -exec sh -c 'readelf -h "$1" | grep -qE "Machine:.*'"$want"'" || echo "$1"' _ {} \; | wc -l)
  echo "native modules: $(find "$tmp/b" -name '*.so' | wc -l), wrong ABI: $bad"
  "$BT/aapt" dump xmltree "$apk" AndroidManifest.xml | grep -A3 "MiningService" | grep -c foregroundServiceType \
    | sed 's/^/MiningService with foregroundServiceType: /'
  "$BT/apksigner" verify --print-certs "$apk" 2>/dev/null | grep "DN:" || true
  rm -rf "$tmp"
  [ "$bad" = "0" ] || { echo "native modules with the wrong ABI" >&2; exit 1; }
done
step "done: $(ls dist/*.apk | tr '\n' ' ')"
