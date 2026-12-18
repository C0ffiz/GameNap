# TwitchDropsMiner Android — notes for Claude

Kivy/KivyMD Android app (python-for-android) that mines Twitch drops. Python 3.14 on device.
Read this before debugging: everything below was learned the hard way.

## Fast loop (use this, don't improvise)

```bash
tools/dev_cycle.sh test              # tests + UI preview with 170 campaigns (~1 min)
tools/dev_cycle.sh                   # + arm64 release APK + checks (~1-2 min incremental)
ARCHS="arm64-v8a armeabi-v7a" tools/dev_cycle.sh
LIVE=1 tools/dev_cycle.sh test       # + engine against the real Twitch API (needs proxy token, below)
```
- Screenshots: `.tdm-dev/preview/*.png` (Read them). Inventory render time is printed: keep it < 0.5 s on desktop (≈4x slower on phones).
- APKs: `dist/TwitchDropsMiner-<version>-<abi>.apk`. Send them with SendUserFile.
- Cloud sessions: the environment setup script installs everything (`tools/setup_android_build.sh`,
  `tools/fetch_p4a_sources.sh`, venvs `~/.venv-tdm` tests/engine, `~/.venv-tdm-ui` Kivy preview).
- First build on a fresh machine takes ~25 min per ABI (compiles CPython, SDL, Kivy...); later builds reuse
  `.buildozer/` and take ~1 min. Run long builds detached: `setsid nohup ... &` (worker restarts kill children).

## Live test on a Twitch account (no phone needed)

The engine (`core/`) runs headless: `python tools/headless.py --proxy-token --minutes 5`.
`--proxy-token` sends a placeholder; the real token comes from an environment **network secret**
(header `Authorization`, value `OAuth <token>`) for hosts `gql.twitch.tv` and `id.twitch.tv`,
added by the user in the environment settings (the app's Settings → "Copy session token" copies
`OAuth <token>`). GQL rejects `Bearer`. PubSub can't authenticate this way (token goes in the
websocket message body): progress then comes from the GQL fallbacks. Video CDN hosts
(`*.hls.ttvnw.net`) are not on the network allowlist, so watch requests fail in the sandbox.
Never ask for the token or password in chat. If the user hands over a token anyway, keep it out of
the repo: `TDM_DATA_DIR=/tmp/<somewhere> python tools/headless.py` (settings.json with the token lives
there; `.tdm-dev/` is git-ignored too). A live run shows login → inventory → "Gathering channels" →
"Watching: <channel>" → `[drop] <name>: x/y`; "Idle — no campaigns available" is correct when no linked
campaign is earnable (badge/emote-only campaigns need Settings → "Mine badge & emote drops").

## Architecture

- `main.py` — Kivy app; asyncio loop on a thread; callbacks → `Clock` (`_update_ui_latest` coalesces).
- `core/twitch_client.py` — engine/state machine (upstream DevilXD/TwitchDropsMiner port). All HTTP via
  `request()` (retries resets/SSL/5xx); `gql_request()`. `core/channel.py` watch = playlist + segment HEADs.
- `core/browser_login.py` + `ui/webview_login.py` + `android_src/.../TokenWebViewClient.java` — login.
- `core/foreground_service.py` + `android_src/.../MiningService.java` — foreground service, same process.
- `ui/screens.py` — all screens. `tools/ui_preview.py` renders them with sample data.
- `recipes/` — local p4a recipes (native aiohttp stack). `ci/patch_p4a.py` — p4a patches.
- `CONTEXT.md` — decision log (append, never delete).

## Pitfalls (each one cost hours)

Twitch:
- Client must stay **ANDROID_APP** (`kd1unb4b3q4t58fwlpcbzcbnm76a8fp`). Its device-code flow is dead
  ("invalid client"); SMARTBOX device-code tokens get `dropCampaigns: null`; WEB fails integrity.
  Login = website implicit grant (`login_url()`), token from the `#access_token=` redirect.
- With a mobile UA Twitch forwards the redirect to `m.twitch.tv/?desktop-redirect=true#access_token=…`:
  accept any `*.twitch.tv` host.
- GQL persisted-query hashes drift: compare `core/constants.py` with upstream DevilXD `constants.py`.

Android / p4a / buildozer:
- buildozer reads `orientation`, not `android.orientation`; env overrides `APP_<SECTION_KEY>` only work for
  keys present in `buildozer.spec` (hence the empty `android.sdk_path =` etc.).
- p4a named Python services run in a separate process → useless as keep-alive. Use `MiningService`.
  It is declared through `p4a.extra_args --native-service=...` with attributes smuggled in the quoted value.
- **p4a reuses an existing dist whenever the recipe names match**: after changing a recipe version, the
  NDK or local recipes, `rm -rf .buildozer/android/platform/build-<abi>` or the change is silently ignored.
- Without recipes, p4a pip-installs the build host's x86_64 wheels (native code silently falls back
  to pure Python on the phone). Native packages need a local `PyProjectRecipe` with
  `check_prebuilt() -> False` (else p4a picks pure `py3-none-any` wheels). A name in Kivy's
  `python_depends` (chardet) can't be a recipe (assertion) → `PIP_NO_BINARY=chardet`.
- p4a v2026.05.09 + Python 3.14: kivy must be 2.3.1 (2.3.0 needs Cython 3.0.0); NDK r28c (16 KB pages);
  `libltdl-dev` needed for libffi; don't self-upgrade pip in the build venv (patched).
- KivyMD is pinned (commit in `buildozer.spec`); master breaks APIs. `MDButton` mis-sizes on phones
  (circles with overflowing text): use `small_button()` (plain Kivy Button).
- Building many KivyMD widgets is slow (170 inventory cards froze the phone ~15 s, also on app resume):
  paginate (`InventoryTabScreen.PAGE_SIZE`), prefer plain Kivy widgets for repeated items.
- Network sandbox: github.com `/archive/` tarballs are blocked (git clone works) →
  `tools/fetch_p4a_sources.sh`. `yes | buildozer` + pipefail → exit 141 (handled).

## Release

- Signing: `P4A_RELEASE_KEYSTORE*` env (local) / `ANDROID_KEYSTORE_*` repo secrets (CI). Same key for every
  release, or updates won't install. Debug-key builds can't update release-key installs (uninstall first).
- CI (`.github/workflows/build-android.yml`): tag `vX.Y.Z` → arm64-v8a + armeabi-v7a release APKs + universal
  debug APK → GitHub release. Bump `version` in `buildozer.spec` and `core/version.py` together.
- The Actions API (runs, secrets) is not reachable from cloud sessions; releases/tags via git and REST are.
