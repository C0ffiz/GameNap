[app]
title = TwitchDropsMiner
package.name = twitchdropsminer
package.domain = io.github.c0ffiz

source.dir = .
source.include_exts = py,png,jpg,kv,atlas,json,txt

version = 1.2.0
# charset_normalizer is listed by name (underscore) on purpose: as a transitive dependency
# p4a resolves it to an Android wheel that the build host's pip refuses to install.
# KivyMD is pinned to the commit the app was developed against (KivyMD master moves fast
# and breaks APIs; it got ~500 commits between March and December 2026).
requirements = python3,kivy==2.3.1,https://github.com/kivymd/KivyMD/archive/d668d8b2b3d9eb54517892f613ffe34d9914517a.zip,materialyoucolor,asynckivy,asyncgui,pillow,pyjnius,certifi,android,plyer,aiohttp,yarl,aiosignal,frozenlist,multidict,attrs,propcache,idna,aiohappyeyeballs,typing-extensions,charset_normalizer

android.permissions = INTERNET,ACCESS_NETWORK_STATE,FOREGROUND_SERVICE,FOREGROUND_SERVICE_DATA_SYNC,POST_NOTIFICATIONS,WAKE_LOCK,RECEIVE_BOOT_COMPLETED,REQUEST_IGNORE_BATTERY_OPTIMIZATIONS

# Java sources compiled into the APK (android_src/io/github/c0ffiz/twitchdropsminer/):
#  - MiningService: foreground service running in the app's own process, keeping the
#    mining engine alive in the background (core/foreground_service.py drives it).
#  - TokenWebViewClient: captures the access token during the website login.
android.add_src = android_src
# Declares MiningService in the manifest. p4a's --native-service only writes
# android:name, so the extra attributes ride along inside the quoted value
# (foregroundServiceType is mandatory on Android 14+).
p4a.extra_args = '--native-service=io.github.c0ffiz.twitchdropsminer.MiningService" android:foregroundServiceType="dataSync" android:exported="false'

android.api = 34
android.minapi = 24
android.ndk = 25b
android.ndk_api = 24
android.archs = arm64-v8a

# SDK/NDK/p4a locations: left empty here (= buildozer downloads its own) and filled in
# by tools/build_apk.sh and the CI through buildozer's APP_<KEY> env overrides, e.g.
# APP_ANDROID_SDK_PATH. buildozer only applies an override to a key present in this file.
android.sdk_path =
android.ndk_path =
p4a.source_dir =
# The local build and CI pre-install the SDK and set APP_ANDROID_SKIP_UPDATE=True:
# buildozer's auto-update picks the newest build-tools even when it is an
# unreleased "rc" (e.g. 38.0.0rc2), which sdkmanager then fails to install.
android.skip_update = False
android.accept_sdk_license = True
# Local recipes (recipes/): aiohttp 3.13 in pure-Python mode, see recipes/aiohttp/__init__.py
p4a.local_recipes = ./recipes
# Fallback when p4a.source_dir is empty; tools/ and CI use a patched clone of tag v2026.05.09
p4a.branch = master

fullscreen = 0
# buildozer reads "orientation" (the old "android.orientation" key is ignored and the
# default is landscape, which made the loading screen show up in landscape).
orientation = portrait

# Loading screen and launcher icon (regenerate with: python tools/make_artwork.py).
# presplash_color must match the background colour of assets/presplash.png.
presplash.filename = %(source.dir)s/assets/presplash.png
android.presplash_color = #1B0A33
icon.filename = %(source.dir)s/assets/icon.png

source.exclude_dirs = venv,tools,ci,recipes,tests,android_src,.tdm-dev,.github,bin
source.exclude_patterns = venv/*,tests/*,docs/*,README.md,LICENSE,*.pyc,*.pyo,__pycache__/*,*.log,*.zip,*.tar.gz,*.tar.bz2,*.rar,*.7z,*.dmg,*.exe,*.msi,*.deb,*.rpm,*.pkg,*.apk,*.ipa,*.dSYM/*,*.so,*.dylib,*.dll,*.lib,*.a,*.o,*.obj,*.class,*.jar,*.war,*.ear,*.sar,*.par,*.rar,*.tar,*.gz,*.bz2,*.xz,*.lzma,*.lz,*.lzo,*.lz4,*.snappy,*.zst,*.zstd,*.br,*.bz2,*.gz,*.lzma,*.xz,*.z,*.Z,*.zip,*.7z,*.rar,*.tar.gz,*.tar.bz2,*.tar.xz,*.tar.lzma,*.tar.lz,*.tar.lz4,*.tar.snappy,*.tar.zst,*.tar.zstd,*.tar.br,*.tar.bz2,*.tar.gz,*.tar.lzma,*.tar.lz,*.tar.lz4,*.tar.snappy,*.tar.zst,*.tar.zstd,*.tar.br,*.tar.bz2,*.tar.gz,*.tar.lzma,*.tar.lz,*.tar.lz4,*.tar.snappy,*.tar.zst,*.tar.zstd,*.tar.br

[buildozer]
log_level = 2
warn_on_root = 1
