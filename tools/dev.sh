#!/usr/bin/env bash
# One entry point for everything a change needs. See CLAUDE.md.
#   tools/dev.sh test               every test: UI (~2 s) + engine + Android shell (~1 min cold, seconds warm)
#   tools/dev.sh ui                 only the UI test; screenshots in .dev/preview/
#   tools/dev.sh claim              only the free-game claim script, against stand-ins of the store
#   tools/dev.sh apk [release]      debug APK (or signed release, needs ANDROID_KEYSTORE_*) into dist/
#   tools/dev.sh notes              text of the GitHub release, from CHANGELOG.md
#   tools/dev.sh run [options]      the real engine + UI on http://localhost:8787 (--data DIR, --minutes N…)
#   tools/dev.sh setup              installs the Android SDK parts (cloud sessions: environment setup script)
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_HOME:=$HOME/android-sdk}"; export ANDROID_HOME
version=$(sed -n 's/^app.version=//p' gradle.properties)
gradle() { ./gradlew -q "$@" 2>&1 | { grep -vE '^Picked up |^$|^Wrote (HTML|SARIF) report|^\s+at (java|jdk|org\.junit|org\.gradle|kotlin)' || true; }; }

case "${1:-test}" in
  ui) node tools/ui_test.mjs ;;
  claim) node tools/claim_test.mjs ;;
  test)
    # the UI's sample data is compared with the engine's real snapshots in AppTest
    node -e 'import("./tools/ui_sample.mjs").then(m => require("fs").writeFileSync("tools/ui_sample.json", JSON.stringify(m.sampleState())))'
    node tools/ui_test.mjs & ui=$!
    node tools/claim_test.mjs & claim=$!
    failed=0
    gradle --continue :core:test :app:testDebugUnitTest :app:lintDebug || failed=1
    wait $ui || failed=1; wait $claim || failed=1
    python3 - <<'PY'
import glob, re
total = 0
for f in sorted(glob.glob("*/build/test-results/*/*.xml")):
    name, tests, skipped, failures, errors = re.search(r'<testsuite name="(?:.*\.)?(\w+)" tests="(\d+)" skipped="(\d+)" failures="(\d+)" errors="(\d+)"', open(f).read()).groups()
    total += int(tests)
    print(f"{name}: {tests} tests, {int(failures) + int(errors)} failed")
    for test, message in re.findall(r'<testcase name="([^"]+)"[^>]*>\s*<failure message="([^"]*)', open(f).read()):
        print(f"  FAILED {test}: {message[:300]}")
print(f"{total} engine/Android tests")
PY
    exit $failed
    ;;
  apk)
    kind=${2:-debug}
    if [ "$kind" = release ] && [ -z "${ANDROID_KEYSTORE_FILE:-}" ]; then echo "set ANDROID_KEYSTORE_FILE, ANDROID_KEYSTORE_PASSWORD, ANDROID_KEY_ALIAS and ANDROID_KEY_PASSWORD" >&2; exit 1; fi
    gradle ":app:assemble${kind^}"
    mkdir -p dist
    out="dist/GameNap-$version$([ "$kind" = debug ] && echo -debug || true).apk"
    cp "app/build/outputs/apk/$kind/app-$kind.apk" "$out"
    tools=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)
    "$tools/aapt2" dump badging "$out" | grep -oE "package: name='[^']+' versionCode='[0-9]+' versionName='[^']+'|minSdkVersion:'[0-9]+'|targetSdkVersion:'[0-9]+'"
    "$tools/apksigner" verify --print-certs "$out" 2>/dev/null | grep "SHA-256" | head -1
    ls -lh "$out" | awk '{print $5, $9}'
    ;;
  notes)
    awk -v v="$version" '$0 == "## " v { on = 1; next } /^## / { on = 0 } on' CHANGELOG.md | sed '/./,$!d'
    cat <<'TXT'

---

**Which file?** `GameNap-….apk` works on every phone with Android 7.0 or newer. It updates GameNap and keeps the logins; TwitchDropsMiner (1.x) is a different app, uninstall it afterwards. `…-debug.apk` installs next to it, for bug reports.

**Install:** download it, allow "Install unknown apps" for the browser when asked, and open it.
TXT
    ;;
  run) shift; gradle :dev:installDist; exec dev/build/install/dev/bin/dev "$@" ;;
  setup)
    if [ ! -x "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" ]; then
      mkdir -p "$ANDROID_HOME/cmdline-tools"; tmp=$(mktemp -d)
      curl -fsSL -o "$tmp/tools.zip" https://dl.google.com/android/repository/commandlinetools-linux-13114758_latest.zip
      unzip -q "$tmp/tools.zip" -d "$tmp"; rm -rf "$ANDROID_HOME/cmdline-tools/latest"; mv "$tmp/cmdline-tools" "$ANDROID_HOME/cmdline-tools/latest"; rm -rf "$tmp"
    fi
    yes | "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" "platforms;android-36" "build-tools;36.0.0" > /dev/null || [ $? -eq 141 ]
    ./gradlew -q :core:testClasses :dev:installDist :app:assembleDebug :app:testDebugUnitTest || true # fills the caches
    ;;
  *) sed -n '2,10p' "$0"; exit 1 ;;
esac
