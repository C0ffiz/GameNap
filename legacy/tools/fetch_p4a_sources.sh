#!/usr/bin/env bash
# Pre-fetch, with `git clone`, the recipe sources that python-for-android normally
# downloads as GitHub "/archive/<tag>" tarballs. Needed only on networks where those
# archive downloads are refused but git clones work (sandboxed cloud dev machines);
# CI and normal machines don't need it.
#
# Writes $P4A_SOURCES/p4a-sources.env, which tools/build_apk.sh sources when present:
#   P4A_<recipe>_DIR  -> p4a copies that directory instead of downloading
#   TDM_KIVYMD_SRC    -> local KivyMD checkout used instead of the GitHub zip URL
#
# Versions must match the p4a release pinned in tools/setup_android_build.sh and
# the requirements in buildozer.spec.
set -euo pipefail

SRC="${P4A_SOURCES:-$HOME/p4a-sources}"
ENV_FILE="$SRC/p4a-sources.env"
mkdir -p "$SRC"
: > "$ENV_FILE.tmp"

# clone <recipe> <github owner/repo> <tag or commit>
clone() {
  local recipe="$1" repo="$2" ref="$3"
  local dir="$SRC/$recipe-$ref"
  if [ ! -e "$dir/.git" ]; then
    echo "==> $recipe: $repo @ $ref"
    rm -rf "$dir"
    if ! git clone -q --depth 1 --branch "$ref" "https://github.com/$repo.git" "$dir" 2>/dev/null; then
      # plain commit ids can't be passed to --branch
      git init -q "$dir"
      git -C "$dir" fetch -q --depth 1 "https://github.com/$repo.git" "$ref"
      git -C "$dir" checkout -q FETCH_HEAD
    fi
  fi
  echo "export P4A_${recipe}_DIR=\"$dir\"" >> "$ENV_FILE.tmp"
}

# p4a v2026.05.09 recipe versions whose url is a github.com/<repo>/archive/ tarball
clone hostpython3 python/cpython v3.14.2
echo "export P4A_python3_DIR=\"$SRC/hostpython3-v3.14.2\"" >> "$ENV_FILE.tmp"
clone libffi libffi/libffi v3.4.2
clone sqlite3 sqlite/sqlite version-3.50.4
clone jpeg libjpeg-turbo/libjpeg-turbo 2.0.1
clone png pnggroup/libpng v1.6.37
clone pillow python-pillow/Pillow 11.3.0
clone pyjnius kivy/pyjnius 1.7.0
# buildozer.spec pins kivy==2.3.1 (the recipe default; 2.3.0 needs Cython 3.0.0, too old for Python 3.14)
clone kivy kivy/kivy 2.3.1

# KivyMD: same commit as the zip URL in buildozer.spec
KIVYMD_REF="$(grep -o 'KivyMD/archive/[0-9a-f]\{40\}' "$(dirname "$0")/../buildozer.spec" | cut -d/ -f3)"
KIVYMD_DIR="$SRC/kivymd-$KIVYMD_REF"
if [ ! -e "$KIVYMD_DIR/.git" ]; then
  echo "==> KivyMD @ $KIVYMD_REF"
  rm -rf "$KIVYMD_DIR"
  git init -q "$KIVYMD_DIR"
  git -C "$KIVYMD_DIR" fetch -q --depth 1 https://github.com/kivymd/KivyMD.git "$KIVYMD_REF"
  git -C "$KIVYMD_DIR" checkout -q FETCH_HEAD
fi
echo "export TDM_KIVYMD_SRC=\"$KIVYMD_DIR\"" >> "$ENV_FILE.tmp"

mv "$ENV_FILE.tmp" "$ENV_FILE"
echo "Wrote $ENV_FILE"
