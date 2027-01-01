# Project Context for Copilot Agent

---

## How to use this file across chat sessions

GitHub Copilot Premium requests have a token limit per session. When a session ends:
1. **Start a new chat** — the previous conversation is gone, but this file persists on disk.
2. **Always attach `CONTEXT.md` and `copilot-instructions.md`** at the start of the new chat (drag them into the attachment area, or use `#file`).
3. **Tell the agent which session to do next** — e.g. "do S6".
4. The agent must read the target file(s) and the upstream equivalent before making any changes.
5. After completing a session, the agent updates the Summary Table (marks ✅, advances "Next") and updates the Decisions Log if new choices were made.

**Never remove old decisions from the log** — they prevent the next session from re-debating settled questions.

---

## Summary Table — Full Plan at a Glance

| # | Session | File | Type | Tier |
|---|---|---|---|
| ✅ | Done | `core/version.py` | port | — |
| ✅ | Done | `core/exceptions.py` | port | — |
| ✅ | Done | `core/constants.py` | gap-check vs upstream | — |
| ✅ | Done | `core/utils.py` | gap-check vs upstream | — |
| ✅ | Done | `core/settings.py` | gap-check + Android paths | — |
| ✅ | Done | `core/cache.py` | gap-check | — |
| ✅ | Done | `core/notifications.py` | Android rewrite | — |
| ✅ | Done | `core/inventory.py` Part A | structure audit vs upstream | 🟠 Medium |
| ✅ | Done | `core/inventory.py` Part B | Android adaptation | 🟠 Medium |
| ✅ | Done | `core/channel.py` Part A | structure audit vs upstream | 🟠 Medium |
| ✅ | Done | `core/channel.py` Part B | Android adaptation | 🟠 Medium |
| ✅ | Done | `core/websocket_client.py` Part A | structure audit vs upstream | 🔴 Heavy |
| ✅ | Done | `core/websocket_client.py` Part B | Android adaptation | 🔴 Heavy |
| ✅ | Done | `core/twitch_client.py` Part A | device code OAuth (Phase 7) | 🔴 Heavy |
| ✅ | Done | `core/twitch_client.py` Part B | mining loop + callbacks audit | 🔴 Heavy |
| ✅ | Done | `main.py` | callbacks + ScreenManager prep | 🟠 Medium |
| ✅ | Done | `ui/screens.py` Part A | MDBottomNavigation shell (Phase 1) | 🔴 Heavy |
| ✅ | Done | `ui/screens.py` Part B | LoginScreen device code UI (Phase 2) | 🟠 Medium |
| ✅ | Done | `ui/screens.py` Part C | MainTab (Phase 3) | 🟠 Medium |
| ✅ | Done | `ui/screens.py` Part D | InventoryTab (Phase 4) | 🟠 Medium |
| ✅ | Done | `ui/screens.py` Part E | SettingsTab + HelpTab (Phases 5+6) | 🟠 Medium |
| ✅ | Done | `ui/screens.py` Part F | LogsScreen + ChannelsScreen (Phase 8) | 🟢 Light |
| ✅ | Done | Import audit | all `core/` + `ui/` | ⚫ Integration |
| ✅ | Done | `buildozer.spec` + `requirements.txt` | dependency audit | 🟠 Medium |
| ✅ | Done | Bug fix: GQL headers | add X-Device-Id, Client-Session-Id, Origin, Referer; auto-start mining | 🟠 Medium |
| ✅ | Done | Bug fix: `failed integrity check` | switch WEB → ANDROID_APP; drop `_ensure_integrity()`; add client_id mismatch check | 🟠 Medium |

---

## Android Debug Workflow

Device: Samsung Galaxy S23 FE (SM-S711B) connected via USB — `adb devices` shows `RXCX800EP6L`.
Package: `io.github.c0ffiz.twitchdropsminer`
Activity: `org.kivy.android.PythonActivity`
Build output: `bin/*.apk` (buildozer android debug)

### Debug loop (agent-assisted)
```
User tests on S23 FE → finds an issue
  ↓
User describes the problem to the agent
  ↓
Agent reads relevant source files
  ↓
Agent modifies code (adds/adjusts debug output, fixes logic)
  ↓
Agent runs in terminal:
  adb logcat -s python:* AndroidRuntime:E *:F   ← capture latest crash/trace
  adb push <file.py> /sdcard/ && adb shell run-as io.github.c0ffiz.twitchdropsminer cp /sdcard/<file.py> files/app/<file.py>
                                  ← push changed .py files only (no rebuild needed)
  buildozer android debug → adb install -r bin/*.apk
                                  ← only if native deps changed
  adb shell am force-stop io.github.c0ffiz.twitchdropsminer && adb shell am start -n io.github.c0ffiz.twitchdropsminer/org.kivy.android.PythonActivity
                                  ← restart app
  ↓
User tests again
```

### Quick ADB commands
```bash
# View Python logs (most useful)
adb logcat -s python:* AndroidRuntime:E *:F

# Install latest build
adb install -r bin/*.apk

# Restart app (no reinstall)
adb shell am force-stop io.github.c0ffiz.twitchdropsminer
adb shell am start -n io.github.c0ffiz.twitchdropsminer/org.kivy.android.PythonActivity

# Push a single changed Python file (fast iteration)
adb push main.py /sdcard/
adb shell run-as io.github.c0ffiz.twitchdropsminer cp /sdcard/main.py files/app/main.py

adb push ui/screens.py /sdcard/
adb shell run-as io.github.c0ffiz.twitchdropsminer cp /sdcard/screens.py files/app/ui/screens.py

adb push core/twitch_client.py /sdcard/
adb shell run-as io.github.c0ffiz.twitchdropsminer cp /sdcard/twitch_client.py files/app/core/twitch_client.py
```

### What is already instrumented (as of debug-setup session)
- `logging.basicConfig(level=DEBUG)` — all `logger.debug/info/warning/error/critical` calls appear in logcat tagged `python`
- `sys.excepthook` + asyncio exception handler — any uncaught exception prints full traceback to logcat
- `main.py` — `build()`, `_start_device_login()`, `_start_login_validation()`, all 10 callbacks, `start_mining()`, `stop_mining()`, `logout()`, `on_start()`, `on_stop()` all emit `[TwitchDrops]` debug lines
- `ui/screens.py` — `_on_switch_tabs()`, each `on_enter()`, `show_login_code()`, `update_inventory()`, `update_channels()` all emit `[TwitchDrops.UI]` debug lines
- `core/twitch_client.py` — `_callback()` logs every callback dispatch by name; GQL request payloads logged at DEBUG

---

## ⚠️ Current Status / Next Steps

After the ANDROID_APP switch the **saved WEB token will fail** (client_id mismatch → `login()` raises `LoginException` → `_start_login_validation` falls back to device login screen automatically). Users will need to log in once with the new ANDROID_APP device code. That is expected and handled.

**Pending verification on device (S23 FE):**
1. Build APK with `buildozer android debug`, install with `adb install -r bin/*.apk`.
2. Run `adb logcat -s python:* AndroidRuntime:E *:F`, then launch app.
3. Expect `build(): no saved token → LoginScreen + device login` in logcat.
4. Complete device login → look for `on_login_success: navigating to AppScreen` + `start_mining() called`.
5. Confirm `fetch_inventory()` succeeds (no `GQLException` in log).
6. Confirm `InventoryTabScreen` displays campaigns.
7. If GQL still fails, capture the **exact error message** and the `GQL request payload` line that precedes it.

---

## Decisions Log

These are design choices already made. Do NOT reverse or re-debate them.

| Decision | Rationale |
|---|---|
| `proxy` field stored as `str` (not `yarl.URL`) in `settings.py` | Avoids yarl dependency at settings-import time; `aiohttp` accepts str URLs |
| `BACKGROUND_WATCH_INTERVAL` removed from `constants.py` | Was defined but never referenced anywhere in the project |
| Dead GQL aliases (`GetDropCampaigns`, `GetInventory`, `GetDirectory`) removed from `constants.py` | Callers already use canonical names (`Campaigns`, `Inventory`, `GameDirectory`) |
| `PIL` imported lazily in `cache.py` via `try/except` with `_HAS_PIL` flag | Pillow is not installed in the dev venv; guards `_hash()` and `get()` with `RuntimeError` |
| `ImageCache` is unused by any other module today | Not yet wired into `TwitchClient`; reserved for future drop image display in UI |
| `webopen()` in `utils.py` uses Android Intent → `webbrowser` fallback | Desktop `LD_LIBRARY_PATH` workaround is not needed on Android |
| `lock_file()` in `utils.py` is a no-op stub | Android sandbox is single-process; OS-level file locking unavailable and unnecessary |
| `task_wrapper` critical path uses `core.twitch_client.TwitchClient` (not upstream `from twitch import Twitch`) | Avoids circular import on Android; same runtime behaviour |
| `Settings.__init__` takes no args (no `ParsedArgs`) | No CLI on Android; env-var overrides still apply |
| `Settings.load()` / `migrate()` split out of `__init__` | Allows deferred init after `App.user_data_dir` is ready |
| `get_app_paths()` deferred function (not module-level constants) | `App.user_data_dir` is only available after Kivy App starts |
| `notifications.py` has `_APPRISE_AVAILABLE` + `_PLYER_AVAILABLE` guards | Both are optional on Android build; code degrades gracefully |
| `AndroidNotification` class added (no upstream base) | Thin plyer wrapper for on-device toast/system notifications |
| `AppriseNotifier` unchanged from upstream logic | Discord/webhook logic is platform-agnostic; only import guard differs |
| `BaseDrop.generate_claim()` uses `settings.user_id` directly | `get_auth()` doesn't exist on `TwitchClient`; user_id already stored in `settings.user_id` |
| `BaseDrop.claim()` fires `update_inventory()` on success | InventoryTab must refresh when a drop is claimed; `notify_drop` alone does not update the tab |
| `TimedDrop._on_state_changed()` calls `self._twitch.update_drop(self)` | Replaces upstream `gui.inv.update_drop(self)`; fires `on_drop` callback to keep Main tab progress bar current |
| `_gui_channels` slot removed from `Channel.__slots__` | Was always `None`; `display()` and `remove()` now use `update_channels()` directly; dead slot removed to prevent future confusion |
| `Channel.status_text` returns rich online string | Format: "Online — GameName — 1,234 viewers"; used by ChannelsScreen |
| `Channel.remove()` fires `update_channels()` | Called after `del channels[ch.id]`; ChannelsScreen needs to reflect the removal |
| `Channel._check_drops_enabled()` uses `self._twitch._campaigns` | `_campaigns` is a `dict[str, DropsCampaign]`; matches upstream; previous `{c.id: c for c in inventory}` was O(n) and wrong |
| `MDNavigationBar` from `kivymd.uix.navigationbar`; not the deprecated `MDBottomNavigation` | KivyMD 2.0 renamed `MDBottomNavigation` → `MDNavigationBar`; KV file sets `size_hint_y=None, height=80dp` automatically |
| `AppScreen` inherits from `Screen` (not `BaseScreen`) and uses `MDBoxLayout` as outer layout | Follows KivyMD 2.x official example exactly: MDBoxLayout → MDScreenManager + MDNavigationBar |
| `on_switch_tabs` handler signature is `(self, bar, item, item_icon, item_text)` | Kivy event dispatch prepends the dispatching object; `item_text.lower()` maps to MDScreen names 'main'/'inventory'/'settings'/'help' |
| Tab screen names lowercase match `item_text.lower()`: 'main', 'inventory', 'settings', 'help' | `_NavItem` text must match `MDScreen.name` exactly (case-insensitive via `.lower()`) |
| `HomeScreen`, `InventoryScreen`, `SettingsScreen` removed from `screens.py` | All replaced by `MainTabScreen`, `InventoryTabScreen`, `SettingsTabScreen` inside `AppScreen` |
| `InventoryTabScreen.update_inventory` uses `campaign.status_text` | Added to `DropsCampaign` in S7; safe to reference here |
| `AppScreen` is the single post-login screen in ScreenManager (not `HomeScreen`) | MDBottomNavigation lives inside AppScreen; LoginScreen is the pre-login overlay |
| `ChannelsScreen` and `LogsScreen` remain top-level ScreenManager entries | Pushed on top of AppScreen; back button (`on_key_back`) returns to `'app'` |
| `main.py` `login(oauth_token)` method removed | Device code flow fires `on_login_success` callback instead; no manual token paste |
| `_start_login_validation()` runs `TwitchClient.login()` at startup when saved token exists | On exception, switches back to login screen and restarts device code flow |
| Auto-mining starts after both login paths | `_start_login_validation` calls `start_mining()` on success; `on_login_success` calls `start_mining()` after navigating to AppScreen — ensures inventory is fetched immediately without pressing Start |
| GQL requests include `X-Device-Id` and `Client-Session-Id` headers | Twitch integrity check requires these; `_device_id` (32-char hex) and `_session_id` (16-char hex) generated at `TwitchClient.__init__` via `create_nonce`; session headers expanded to match upstream `auth_state.headers()` |
| GQL requests include `Origin` and `Referer: CLIENT_URL` per-request | Mirrors upstream `auth_state.headers(gql=True)` which adds these for GQL calls; passed as per-request headers on `session.post()` |
| `CLIENT_URL: str` exported from `core/constants.py` | Shim alongside `CLIENT_ID` and `USER_AGENT`; needed by `twitch_client.py` for GQL Origin/Referer headers |
| `login()` verifies `client_id` in `/oauth2/validate` response matches `CLIENT_ID` | Mirrors upstream `_AuthState._validate()` client mismatch check; catches stale tokens from a previous client type (e.g. old WEB token when client switched to ANDROID_APP) and raises `LoginException` so the caller falls back to device login |
| `_ensure_integrity()` removed; `Client-Integrity` header not sent | `integrity.twitch.tv` DNS does not resolve in the target environment; ANDROID_APP client type does not require the Client-Integrity JWT — upstream TwitchDropsMiner uses ANDROID_APP without any integrity token and GQL works correctly |
| `DEFAULT_CLIENT_TYPE = ClientType.ANDROID_APP` (not `WEB`) | Device code OAuth tokens are issued for the client ID used to request them; ANDROID_APP matches upstream exactly and does NOT trigger the `failed integrity check` GQL error that WEB triggers; the old WEB decision only held when tokens were pasted manually from the browser — since we use device code exclusively, ANDROID_APP is the correct choice |
| `WebsocketPool.remove_topics` uses upstream recycling loop | Android had simplified version that only stripped empty-last-WS; upstream recycles underfull websockets into fewer connections — bug fixed in S10 |
| `_handle_topics` uses `settings.oauth_token` directly (no `get_auth()`) | `get_auth()` doesn't exist on `TwitchClient`; decision carried forward from S10 audit |
| `_handle_topics` strips `oauth:` prefix before sending to PubSub | `settings.oauth_token` may contain `oauth:` prefix from old manual-paste login; PubSub requires bare access token; inlined strip avoids calling private `_clean_token` across module boundary |
| `_handle_topics` returns early if auth token is empty | Defensive guard: if token is somehow falsy after login (shouldn't happen but possible race), skip topic update with warning rather than send `auth_token: null` to Twitch |
| `set_status(refresh_topics=True)` logs topic count on Android | Replaces upstream GUI websocket widget counter; keeps diagnostics visible in `ws_logger.debug` output |
| `start_device_login()` uses two independent `aiohttp.ClientSession` context managers | One for the device code POST, one for the polling loop — avoids polluting the main mining session; dedicated auth session torn down when polling completes or code expires |
| `start_device_login()` handles expiry via `datetime` comparison, not `invalidate_after` | Android `request()` ctx manager has no `invalidate_after` param; polling loop checks `datetime.now(utc) >= expires_at` and breaks to outer loop to fetch a new code |
| `start_device_login()` calls `close_session()` before `login()` on success | Forces `get_session()` to rebuild the main aiohttp session with the new `Authorization: OAuth <token>` header |
| `on_login_success` callback fired by `start_device_login()` after `login()` validates | UI registers this callback to navigate from LoginScreen to AppScreen (bottom nav) |
| `self.channels` typed as `OrderedDict[int, Channel]` in `TwitchClient.__init__` | Matches upstream; Python 3.7+ dicts are ordered but `OrderedDict` makes intent explicit and removes `type: ignore` on the `_run()` channels alias |
| `_watch_loop()` always queries GQL after each 20s sleep (no `minute_almost_done` guard) | Android has no GUI progress timer; GQL is the only source of drop progress truth; always querying is a safe, correct deviation from upstream |
| 4 unused imports removed from `core/twitch_client.py` | `deepcopy`, `CaptchaRequired`, `ExitRequest`, `create_nonce` — imported but never referenced in the module body; removed to keep the import block honest |
| All other imports in `core/` + `ui/` verified clean | Syntax OK + runtime import OK for all non-Kivy modules; `yarl` in `channel.py` is fine (transitive aiohttp dep); `aiohttp` guard in `notifications.py` is already correct |

---

### December 2026 decisions (Twitch API changes + multi-drop UI)

| Decision | Rationale |
|---|---|
| Login = Twitch website in an in-app WebView (OAuth implicit grant, `core/browser_login.py` + `ui/webview_login.py`); client stays ANDROID_APP; device code flow removed | Twitch's `/oauth2/device` answers ANDROID_APP with `invalid client` (~Oct 2026). The clients that still accept device codes can't mine: SMARTBOX tokens get `dropCampaigns: null` from ViewerDropsDashboard (verified live), WEB-family clients fail the integrity check. Upstream DevilXD switched to the same implicit grant with a real browser. Saved ANDROID_APP tokens keep working |
| All HTTP goes through `TwitchClient.request()` with retries | Mirrors upstream: connection resets, timeouts, TLS errors (`[SSL: APPLICATION_DATA_AFTER_CLOSE_NOTIFY]`), truncated payloads and 5xx are retried with back-off instead of crashing the mining loop |
| Watch method = playlist GET + segment HEAD every 20 s (`Channel.send_watch`) | Upstream switched in Oct 2026; Spade kept as `_send_watch_spade` |
| Foreground service = named p4a service `TDMService` with `foregroundServiceType=dataSync` in `buildozer.spec` | The generic `org.kivy.android.PythonService` has no type in the manifest: `startForeground()` throws `MissingForegroundServiceTypeException` on Android 14+. The old CI manifest/Java patches no longer matched p4a and were removed |
| Local p4a recipe `recipes/aiohttp` = aiohttp 3.13 pure Python | p4a's recipe pins aiohttp 3.8.3 whose C code doesn't compile for Python 3.14 |
| p4a pinned to `v2026.05.09`, KivyMD pinned to commit `d668d8b` | Cloning master made builds pick up new Python/KivyMD versions silently |
| `orientation = portrait` (not `android.orientation`) | buildozer ignores `android.orientation`; default landscape made the loading screen landscape |
| One stream at a time; several drops in parallel | Twitch credits watch time to one stream per account (upstream warns watching another stream breaks mining), but every eligible campaign of that stream progresses. `TwitchClient.get_active_drops()` + `on_drops` callback; `refresh_progress()` re-reads Inventory minutes every 5 min |
| Per-campaign pause = `settings.paused_campaigns` (campaign IDs) | Checked in GAMES_UPDATE, CHANNELS_FETCH, `can_watch`, `get_active_campaign`; toggled from the Inventory tab via `App.run_in_miner()` (thread-safe) |
| UI gets snapshots (`dict(channels)`, `list(inventory)`) | Iterating the live dict on the Kivy thread while the miner mutates it raises `RuntimeError` and kills the app |

### December 2026 decisions, part 2 (login fix, background, native builds, releases)

| Decision | Rationale |
|---|---|
| Token accepted on any https `twitch.tv` host; `TokenWebViewClient` (Java, `android_src/`) captures it at navigation time | With a mobile user agent Twitch forwards `www.twitch.tv/#access_token=…` to `m.twitch.tv/?desktop-redirect=true#access_token=…`; the old www-only check left the login stuck on "Logging in on twitch.tv…" |
| Foreground service = `MiningService` (Java) in the app process, declared via `p4a.extra_args --native-service` with `foregroundServiceType="dataSync"` | p4a Python services always run in a separate `:service_<name>` process, so the old TDMService protected nothing; the engine runs in the app process |
| aiohttp 3.14.5, multidict 7.3.0, yarl, frozenlist, propcache compiled natively by local `PyProjectRecipe`s (`check_prebuilt` returns False) | p4a otherwise pip-installs the build host's x86_64 wheels (fall back to slow pure Python on the phone); PyPI has no Android wheels for them and p4a's prebuilt lookup would pick the pure `py3-none-any` ones. aiohttp 3.13 required multidict < 7 |
| chardet via `PIP_NO_BINARY=chardet` (pure Python from source), not a recipe | Kivy lists chardet in `python_depends`; a recipe with the same name trips p4a's "recipe and python module" assertion |
| NDK r28c | p4a's recommended NDK for Python 3.14; 16 KB-aligned native libraries for Android 15+ devices with 16 KB pages |
| Release APKs per ABI (`arm64-v8a`, `armeabi-v7a`) + universal debug; CI matrix publishes them on `v*` tags; signing from repository secrets | One release key across versions so updates install over the previous version |

## Current File Status

State of each file in `TwitchDropsMiner-Android/core/` as of the last completed session.

| File | Status | Notes |
|---|---|---|
| `core/version.py` | ✅ complete | Straight port; exposes `VERSION` tuple and `__version__` string |
| `core/exceptions.py` | ✅ complete | All upstream exceptions present; `RequestInvalid` added for device code expiry |
| `core/constants.py` | ✅ complete | Dead aliases and `BACKGROUND_WATCH_INTERVAL` removed; `get_app_paths()` deferred fn replaces hardcoded paths; `DEFAULT_CLIENT_TYPE = ClientType.WEB` |
| `core/utils.py` | ✅ complete | No changes needed; all upstream functions present; yarl optional; `webopen` uses Android Intent; `is_network_available` added |
| `core/settings.py` | ✅ complete | No changes needed; Android-specific fields added (`oauth_token`, `user_id`, `username`, `auto_claim`, etc.); deferred `load()`/`migrate()` |
| `core/cache.py` | ✅ complete | PIL wrapped in `try/except`; `_HAS_PIL` guard; returns `str` path not `PhotoImage`; deferred init; `clear()`/`invalidate()` added |
| `core/notifications.py` | ✅ complete | `AndroidNotification` (plyer) added; apprise/plyer both optional-import guarded; `AppriseNotifier` logic identical to upstream |
| `core/inventory.py` | ✅ complete | S6: bugs fixed (`generate_claim`, `_on_state_changed`); S7: post-claim `update_inventory()` added; `TimedDrop.status_text` + `DropsCampaign.status_text` added for InventoryTab |
| `core/channel.py` | ✅ complete | S8: 3 bugs fixed (display, remove, _check_drops_enabled); S9: dead `_gui_channels` slot removed; `Channel.status_text` + `Channel.__str__` added for ChannelsScreen |
| `core/websocket_client.py` | ✅ complete | S10: structure audit + `remove_topics` recycling bug fixed; S11: token cleaning (strip `oauth:` prefix), empty-token guard, topic-count logging in `set_status` |
| `core/twitch_client.py` | ✅ complete | S12: `start_device_login()` added; S13: `channels` typed as `OrderedDict`, `type:ignore` removed, `_watch_loop` logs "No active drop" when both GQL and active-campaign fallback fail |
| `core/translate.py` | 🔲 not audited | Present; not yet scheduled |
| `core/registry.py` | 🔲 not audited | Present; not yet scheduled |
| `main.py` | ✅ complete | S14: ScreenManager → LoginScreen+AppScreen+ChannelsScreen+LogsScreen; on_login_code/on_login_success callbacks; device code flow via _start_device_login/_start_login_validation; login() removed |
| `ui/screens.py` | ✅ complete | S15–S20: all screens done. MDNavigationBar shell, LoginScreen, MainTabScreen, InventoryTabScreen, SettingsTabScreen, HelpTabScreen, AppScreen, ChannelsScreen, LogsScreen — all implemented. ChannelsScreen.update_channels uses `channel.status_text` (fixed S20). |

---

## Goal

Adapt features from `TwitchDropsMiner` (JourneyDocker) into `TwitchDropsMiner-Android` (C0ffiz).

## Architecture difference
- **JourneyDocker**: Uses `tkinter` for GUI (`gui.py` at root level), 4 notebook tabs
- **C0ffiz (mine)**: Uses `Kivy/KivyMD` for Android UI (`ui/` folder), bottom navigation

## Key mapping
| JourneyDocker (source) | C0ffiz Android (target) |
|---|---|
| `gui.py` (tkinter) | `ui/screens.py` + KivyMD — DO NOT copy directly |
| Main tab | Main tab inside `MDBottomNavigation` |
| Inventory tab | Inventory tab inside `MDBottomNavigation` |
| Settings tab | Settings tab inside `MDBottomNavigation` |
| Help tab | Help tab inside `MDBottomNavigation` (new) |
| Login dialog (device code) | `LoginScreen` (full-screen overlay, device code flow) |
| `cache.py`, `channel.py`, etc. (root) | `core/` folder equivalents |
| `notifications.py` | KivyMD MDSnackbar + plyer for Android |
| `lang/` | `lang/` folder present; translation not yet wired into UI |
| `settings.py` | `core/settings.py` with `user_data_dir` paths |
| `twitch.py` `_oauth_login()` | `core/twitch_client.py` — device code flow NOT YET implemented |

## Rules for the agent
1. Never replace Kivy/Android UI code with tkinter code.
2. Core logic files (`twitch_client.py`, `websocket_client.py`, etc.) can be closely ported from upstream.
3. File paths and OS calls must be adapted for Android (`App.get_running_app().user_data_dir`).
4. GUI callbacks must use Kivy's `Clock.schedule_once()`, `StringProperty`, `ObjectProperty` — not tkinter variables.
5. Login MUST use the OAuth device code flow — never a manual token paste field.

---

## Implementation Plan

### Phase 1 — Navigation Architecture Redesign
**What:** Replace the flat `ScreenManager` with a proper two-level navigation structure.
**Target structure:**
```
ScreenManager
├── LoginScreen        (full-screen, shown when no token saved)
└── AppScreen          (full-screen shell that owns MDBottomNavigation)
    ├── MainTab        (status, current channel, drop + progress, Start/Stop)
    ├── InventoryTab   (scrollable campaigns list)
    ├── SettingsTab    (switches, account info, logout)
    └── HelpTab        (static help text + app version)
```
**Secondary screens** (pushed on top of AppScreen, back returns to AppScreen):
- `LogsScreen` — reached via top-bar icon on MainTab
- `ChannelsScreen` — reached via top-bar icon on MainTab
**Files to change:** `main.py`, `ui/screens.py`
**Reference:** No upstream equivalent; pure Android UX design decision.

---

### Phase 2 — Login Flow Redesign (Device Code)
**What:** Replace the current manual token-entry `LoginScreen` with the proper OAuth device code flow used by the desktop app.
**Step-by-step flow:**
1. User presses **"Login with Twitch"** button.
2. `TwitchClient.start_device_login()` is called (new async method):
   - POST `https://id.twitch.tv/oauth2/device` with `CLIENT_ID`
   - Receives: `user_code` (8 chars), `verification_uri`, `device_code`, `interval`, `expires_in`
3. Fires callback `on_login_code(user_code, verification_uri)` → `LoginScreen` displays:
   - The code prominently (e.g., `MCWVKSSZ`)
   - A **"Open Twitch Website"** button that calls `webbrowser.open(verification_uri)` (Android opens Chrome/browser intent)
   - A "Waiting for activation…" spinner
4. Background polling loop every `interval` seconds:
   - POST `https://id.twitch.tv/oauth2/token` with `device_code`
   - On HTTP 200: extract `access_token`, save to `settings.oauth_token`, call `on_login_success()`
   - On HTTP 400 (pending): continue polling
   - On code expiry (`expires_in` elapsed): restart from step 2; fire `on_login_code` again with new code
5. `on_login_success()` → navigate to `AppScreen` (bottom nav).
**Files to change:** `core/twitch_client.py` (add `start_device_login` and polling loop), `ui/screens.py` (`LoginScreen` redesign), `main.py` (add `on_login_code` callback route).
**Reference:** `TwitchDropsMiner/twitch.py` → `_AuthState._oauth_login()` — port this logic, removing all GUI calls and routing through callbacks.

---

### Phase 3 — Main Tab
**What:** The `MainTab` inside `MDBottomNavigation` replaces `HomeScreen`.
**UI elements:**
- `MDTopAppBar` with:
  - Title: "TwitchDropsMiner"
  - Trailing icons: channels icon (→ `ChannelsScreen`) and logs icon (→ `LogsScreen`)
- Status card: status string + current username (once logged in)
- Current channel card: channel display name
- Active drop card: drop name + game + `MDLinearProgressIndicator` (minutes progress)
- Start / Stop mining `MDButton`s
**Callbacks consumed:** `on_status`, `on_channel`, `on_drop`, `on_progress`
**Files to change:** `ui/screens.py` — replace `HomeScreen` logic inside new `MainTab` class.

---

### Phase 4 — Inventory Tab
**What:** The `InventoryTab` inside `MDBottomNavigation` replaces `InventoryScreen`.
**UI elements:**
- Scrollable `MDList` of campaigns
- Each `MDListItem` should show:
  - Headline: campaign name
  - Supporting text: game name
  - Trailing text/icon: status (In Progress / Completed / Not Started)
  - Optional: progress bar per drop benefit
**Callbacks consumed:** `on_inventory`
**Files to change:** `ui/screens.py`.
**Reference:** `TwitchDropsMiner/gui.py` → `DropsCampaignView` for data fields to display.

---

### Phase 5 — Settings Tab
**What:** The `SettingsTab` inside `MDBottomNavigation` replaces `SettingsScreen`.
**UI elements:**
- Auto-claim drops toggle (`MDSwitch`)
- Notifications toggle (`MDSwitch`)
- Account section: display username, **Logout** button
- (Optional future) Language selector
**Files to change:** `ui/screens.py`.

---

### Phase 6 — Help Tab (new)
**What:** A static informational screen — no upstream equivalent.
**UI elements:**
- How-to-use text (brief)
- Link to GitHub / README
- App version from `core/version.py`
**Files to change:** `ui/screens.py`.

---

### Phase 7 — Core: Device Code OAuth in `twitch_client.py`
**What:** Add the device code flow (currently missing; the current `login()` only validates an existing token).
**New method:** `start_device_login()` — async method that:
- POSTs to `/oauth2/device`
- Fires `on_login_code` callback
- Enters polling loop (mirrors `_AuthState._oauth_login` from upstream)
- On success, sets `settings.oauth_token = access_token`, calls `settings.save()`, fires `on_login_success`
**Keep existing `login()`** for the validation path (used when a saved token already exists at startup).
**Files to change:** `core/twitch_client.py`, `main.py` (add `on_login_code` and `on_login_success` callbacks).

---

### Phase 8 — Logs & Channels as Secondary Screens
**What:** `LogsScreen` and `ChannelsScreen` remain separate screens but are navigated to from MainTab's top bar, not from a button row inside the tab content.
**Back navigation:** Back button (hardware or toolbar) returns to `AppScreen`.
**Files to change:** `ui/screens.py`, `main.py` (screen registration).

---

## Current known gaps (to be resolved during implementation)
| Gap | Phase |
|---|---|
| No device code flow in `twitch_client.py` | 7 |
| `LoginScreen` uses manual token paste | 2 |
| No `MDBottomNavigation` — flat ScreenManager | 1 |
| No HelpTab | 6 |
| Inventory shows only name+game, no status/progress | 4 |
| `on_login_code` callback not defined anywhere | 2, 7 |
| Language/translation system not wired to UI | future |
| `apprise` added to `buildozer.spec` requirements | Optionally imported in `notifications.py` — must be present in the Android build for webhook notification feature |
| `requests` removed from `requirements.txt` | Never imported; project uses `aiohttp` exclusively; was copied verbatim from upstream |
| `pyjnius` removed from `requirements.txt` | It is a p4a recipe, not a pip package; it cannot install on a Windows dev machine; remains in `buildozer.spec` requirements where it belongs |

---

## Development Workflow

**Repo:** `C0ffiz/TwitchDropsMiner-Android`
**Package:** `io.github.c0ffiz.twitchdropsminer`
**Device:** Samsung Galaxy S23 FE connected via WiFi ADB at `192.168.68.53:5555`

### Full cycle

```
1. Trigger GitHub Actions manually (or via push) to build the APK
2. After build completes, run .\deploy.ps1 in PowerShell to download and install
   - deploy.ps1 does: adb connect → gh run download → adb install -r → launch app
3. Test manually on the Samsung S23 FE
4. Describe the problem to the Copilot Agent
5. Agent reads adb logcat, analyzes the issue, makes code changes
6. Agent decides:
   - If only .py or .kv files changed → do adb push (no rebuild needed)
   - If requirements.txt, buildozer.spec, or any C/Cython file changed → stop and warn
     the user to trigger a new Actions build
7. If doing adb push:
   a. adb shell am force-stop io.github.c0ffiz.twitchdropsminer
   b. For each changed file:
        adb push <file> /sdcard/<filename>
        adb shell run-as io.github.c0ffiz.twitchdropsminer cp /sdcard/<filename> files/app/<path/to/file>
   c. adb shell am start -n io.github.c0ffiz.twitchdropsminer/org.kivy.android.PythonActivity
   d. Inform the user: "Push successful, app restarted. Please test."
8. If rebuild needed: inform the user to go back to step 1
```

### Quick reference — ADB over WiFi setup (one-time)
```bash
# With USB connected first:
adb tcpip 5555
adb connect 192.168.68.53:5555
# Disconnect USB, all subsequent commands use WiFi
```
| `apprise>=1.9.0` added to `requirements.txt` | Mirrors the addition to `buildozer.spec`; allows local dev/testing of webhook notification paths |
| `apprise` removed from `buildozer.spec` requirements | No p4a recipe; C-extension deps fail cross-compile; `notifications.py` already guards with `_APPRISE_AVAILABLE`; plyer handles on-device notifications |
| `android.archs = arm64-v8a` (was armeabi-v7a) | Samsung S23 FE (Snapdragon 8 Gen 1) is 64-bit only; Android 14 One UI 6.1 has no 32-bit userspace; 32-bit-only APK rejected by Package Manager |
| `android.api = 34`, `android.minapi = 24`, `android.ndk_api = 24` | Targets Android 14 requirements; minapi 24 aligns with Kivy's real minimum and avoids ndk_api mismatch |
| `package.domain = io.github.c0ffiz` | `org.example` is a placeholder; changed to GitHub-convention domain before any distribution |
| `WRITE_EXTERNAL_STORAGE`/`READ_EXTERNAL_STORAGE` removed from permissions | Deprecated API 29+, ignored on API 33+; no code path uses external storage — all I/O uses `user_data_dir` |
| `source.exclude_dirs = venv` added to `buildozer.spec` | Ensures entire `venv/` tree is excluded; `venv/*` pattern only excluded top-level children |
| `ssl.create_default_context(cafile=certifi.where())` + `aiohttp.TCPConnector(ssl=...)` | p4a's OpenSSL does not see Android system CA store; explicit certifi bundle required for all HTTPS/WSS |
| `cython==0.29.37` pinned in CI (not 3.x) | `pyjnius` (p4a recipe) is incompatible with Cython 3; run #50 confirmed 0.29.37 works; Cython 3.x broke pyjnius compilation — reverted after run #51 failure |
| `android.sdk_path`/`android.ndk_path` injected at CI runtime via `sed`+`echo` | Buildozer ignores `ANDROID_HOME` env var and downloads its own SDK when `android.sdk_path` is absent; hardcoding CI paths in `buildozer.spec` breaks local builds — injecting at runtime is the correct middle ground |
| `buildozer>=1.5.0`, `python-for-android>=2023.9.0,<2025.0.0` pinned in CI | Unpinned `--upgrade` installs caused non-reproducible builds on breaking p4a HEAD changes |
| `platforms;android-34` + `build-tools;34.0.0` installed in CI | Required to compile against `android.api = 34`; was android-33/33.0.2 |
| `on_start()` requests `Permission.POST_NOTIFICATIONS` at runtime | Android 13+ requires runtime grant; manifest declaration alone is silent-fail |
| `on_stop()` join timeout reduced 5 s → 3 s with alive-check warning | Stays under Android ANR watchdog threshold; logs warning instead of silently timing out |
| `MDNavigationBar` constructed with `add_widget()` loop (not positional args) | Kivy `Widget.__init__(**kwargs)` does not accept positional children; positional pattern raises `TypeError` at app start |
| `charset-normalizer==2.1.1` pinned (not 3.x) | 3.x ships `md.so` C extension; pip installs x86_64 pre-built wheel on CI → `EM_X86_64 instead of EM_AARCH64` crash on arm64 device; **2.3.0 does NOT exist on PyPI** (versions jump 2.1.1 → 3.0.0b1); use 2.1.1 |
| Packages with C extensions and no p4a recipe must use pure-Python-only versions | General rule: check `unzip -l <wheel>.whl \| grep .so` before adding to buildozer.spec; if `.so` present and no p4a recipe → find pure-Python alternative or older version |
| `async-timeout`, `charset-normalizer` added to `buildozer.spec` | aiohttp transitive deps discovered at runtime; full chain now complete — see "aiohttp Dependency Chain" section |
| `asynckivy` + `asyncgui` added to `buildozer.spec` | KivyMD master added `asynckivy` import in `kivymd/uix/appbar/appbar.py`; `asynckivy` depends on `asyncgui`; both must be in requirements or app crashes at import with `ModuleNotFoundError: No module named 'asynckivy'` |

---

## 🛠️ Android Compatibility Remediation Plan

### Root Cause Statement

The error **"Este app não é compatível com a versão mais recente do Android"** on the Samsung Galaxy S23 FE (Android 14 / One UI 6.1) was caused by a **CPU architecture mismatch**.

The build targeted `android.archs = armeabi-v7a` (32-bit ARM only). The Samsung Galaxy S23 FE uses a Snapdragon 8 Gen 1 SoC which is `arm64-v8a` (64-bit ARM). Samsung's Android 14 ships without 32-bit userspace libraries on this device. The Package Manager rejected the APK with the "not compatible" dialog before any Python code ran.

**Primary fix:** `android.archs = arm64-v8a` — **✅ DONE**

**Secondary blockers fixed in the same pass:**
- Missing certifi SSL context → all HTTPS/WSS fails on Android (✅ DONE)
- Cython 0.29.x incompatible with Kivy 2.3.0 p4a recipe (✅ DONE)
- MDNavigationBar positional-arg constructor crash at startup (✅ DONE)

---

### Implementation Status Table

| Step | ID | Priority | Layer | Change | File(s) | Done? |
|---|---|---|---|---|---|---|
| 1 | S-ABI | 🔴 BLOCKER | Build | `android.archs = arm64-v8a` | `buildozer.spec` | ✅ |
| 2 | S-SSL | 🔴 BLOCKER | Network | certifi SSL context in `get_session()` | `core/twitch_client.py` | ✅ |
| 3 | S-API34 | 🟠 HIGH | Build/Manifest | `android.api = 34`; CI installs `platforms;android-34` | `buildozer.spec`, `build-android.yml` | ✅ |
| 4 | S-APPRISE | 🟠 HIGH | Build | Remove `apprise` from `buildozer.spec` requirements | `buildozer.spec` | ✅ |
| 5 | S-CYTHON | 🟠 HIGH | Build | `cython>=3.0.0,<4.0.0` in CI | `build-android.yml` | ✅ |
| 6 | S-P4A-PIN | 🟠 HIGH | Build | Pin `buildozer>=1.5.0`, `python-for-android>=2023.9.0` | `build-android.yml` | ✅ |
| 7 | S-NOTIF-RT | 🟠 HIGH | Permissions | `on_start()` requests `POST_NOTIFICATIONS` at runtime | `main.py` | ✅ |
| 8 | S-FGSTYPE | 🟠 HIGH | Manifest | Add `android:foregroundServiceType` when background service is added | `buildozer.spec` | ⏳ defer — no service declared yet |
| 9 | S-STORAGE | 🟡 MEDIUM | Manifest | Remove `WRITE_EXTERNAL_STORAGE`/`READ_EXTERNAL_STORAGE` | `buildozer.spec` | ✅ |
| 10 | S-VENV | 🟡 MEDIUM | Build | `source.exclude_dirs = venv` | `buildozer.spec` | ✅ |
| 11 | S-P4A-BRANCH | 🟡 MEDIUM | Build | pip-pinned p4a supersedes `p4a.branch`; left as `master` | `buildozer.spec` | ✅ (via pip pin) |
| 12 | S-DOMAIN | 🟡 MEDIUM | Manifest | `package.domain = io.github.c0ffiz` | `buildozer.spec` | ✅ |
| 13 | S-NAVBAR | 🟡 MEDIUM | UI | `MDNavigationBar` built with `add_widget()` loop | `ui/screens.py` | ✅ |
| 14 | S-MINAPI | 🟢 LOW | Manifest | `android.minapi = 24`, `android.ndk_api = 24` | `buildozer.spec` | ✅ |
| 15 | S-PATHS | 🟢 LOW | Build | Remove hardcoded `android.sdk_path`/`android.ndk_path` | `buildozer.spec` | ✅ |
| 16 | S-THEME | 🟢 LOW | UI | `"Purple"` palette — verify in KivyMD 2.x; change to `"DeepPurple"` if ValueError | `main.py` | ⏳ verify on first launch |
| 17 | S-JOIN | 🟢 LOW | Threading | `join(timeout=3)` + alive-check warning | `main.py` | ✅ |

### Post-fix Build Verification Checklist

After the next GitHub Actions run, verify:

1. `unzip -l app.apk | grep "lib/"` → only `lib/arm64-v8a/` entries
2. `aapt dump badging app.apk | grep -E "targetSdk|minSdk"` → `targetSdkVersion:'34'`, `minSdkVersion:'24'`
3. `aapt dump badging app.apk | grep "package: name="` → `io.github.c0ffiz.twitchdropsminer`
4. Side-load on S23 FE → no "not compatible" dialog
5. App opens to LoginScreen, completes device code login, navigates to AppScreen
6. No `CERTIFICATE_VERIFY_FAILED` in LogsScreen
7. Mining auto-starts after login; first notification shows Android permission dialog

---

## 🐛 aiohttp Dependency Chain (fully discovered — as of 2026-03-05)

All of these must be in `buildozer.spec` requirements. They were discovered crash-by-crash because buildozer does not resolve transitive pip deps.

| Dep added | Reason |
|---|---|
| `attrs` | `aiohttp` runtime requirement |
| `propcache` | `yarl 1.23+` requirement |
| `idna` | `aiohttp` requirement |
| `aiohappyeyeballs` | `aiohttp` requirement |
| `typing-extensions` | `aiosignal` requirement |
| `aiosignal` | `aiohttp` requirement |
| `frozenlist` | `aiosignal` requirement |
| `multidict` | `aiohttp` / `yarl` requirement |
| `yarl` | `aiohttp` requirement |
| `async-timeout` | `aiohttp` requirement |
| `charset-normalizer==2.1.1` | `aiohttp` requirement — **PINNED to 2.1.1** (3.x ships `md.so` C extension → x86_64 wheel on CI → arm64 crash; **2.3.0 does NOT exist on PyPI**, use 2.1.1) |
| `asynckivy` | KivyMD master requirement (new dep added in `kivymd/uix/appbar/appbar.py`) |
| `asyncgui` | `asynckivy` transitive requirement |

**Current `requirements =` line in `buildozer.spec`:**
```
requirements = python3,kivy==2.3.0,https://github.com/kivymd/KivyMD/archive/master.zip,materialyoucolor,asynckivy,asyncgui,pillow,pyjnius,certifi,android,plyer,aiohttp,yarl,aiosignal,frozenlist,multidict,attrs,propcache,idna,aiohappyeyeballs,typing-extensions,async-timeout,charset-normalizer==2.1.1
```

**Rule for future deps with C extensions:** If a package has no p4a recipe and ships a `.so` (C extension), pip will install the x86_64 pre-built wheel on the CI runner → crash on arm64 device. Always check for a pure-Python version or find the package's p4a recipe. The `charset-normalizer==2.1.1` pin is the canonical example.

**Current status (as of 2026-03-05, session 2):**
- App launches ✅, login flow works end-to-end ✅ (run 22703238467 APK)
- SSL fix applied to `start_device_login()` — certifi context added to auth sessions ✅
- Device code obtained, user activated code, `on_login_success` fired, mining started ✅
- Inventory: 75 campaigns loaded via GQL ✅
- WebSocket: connected, topics subscribed ✅
- All 4 bottom-nav tabs navigable: Main, Inventory, Settings, Help ✅; Channels screen ✅
- Portrait orientation: `buildozer.spec android.orientation = portrait` added + jnius runtime lock in `main.py on_start()`; **build #22704096398 triggered** — run `.\deploy.ps1` when complete
- LoginScreen redesigned: ScrollView + MDCard code display + "Connecting to Twitch…" initial state + `set_login_status()` error feedback

**p4a adb push caveat discovered:** p4a runs the app entry point (`main.py`) from the pre-compiled `main.pyc` bytecode in `files/app/`. Pushing a new `main.py` only takes effect for IMPORTED modules. Changes to `main.py` itself require a full rebuild. Imported modules (`core/*.py`, `ui/*.py`) all correctly pick up pushed `.py` files since Python 3.11 prefers `.py` over same-dir `.pyc`.

**adb push staging change:** Use `/data/local/tmp/` not `/sdcard/` as the push staging dir. Android 13 SELinux blocks `run-as <pkg> cp /sdcard/...` with "Permission denied" but allows reads from `/data/local/tmp/`.

---

## 2026-12-23 — 2.0: new stack (Kotlin/JVM engine + web UI), Steam and DST

**Why change.** Steam needed a full client protocol; UI work in Kivy was slow to build (25 min first build), slow to
render (170 campaigns froze the phone) and could only be checked roughly without a device.

| Option | Verdict |
|---|---|
| Keep Python/Kivy | No maintained asyncio Steam library; p4a recipes, per-ABI builds, dated look |
| Python engine + web UI | Keeps p4a and all its build problems |
| Rust core + web UI (NextSAM) | Everything rewritten, per-ABI native builds |
| Kotlin + Jetpack Compose (Idle Daddy) | Good app, but screens need an emulator or slow screenshot tests |
| **Kotlin/JVM engine + web UI** | JavaSteam (SteamKit port, MIT) does Steam; same bytecode on PC and phone; UI tested in Chromium in 2 s |

**Measured.** First build 25 min → ~1 min; full test run ~1 min → 3–20 s; APK 2 × 26 MB → 1 × 10 MB; rendering 170
campaigns at a 6× CPU slowdown ~0.3 s.

**Licences.** NextSAM is zlib, JavaSteam and dst-gift-bot MIT; Achievement Labs and Idle Daddy are GPL-3: features and
layout ideas only, no code taken.

**Left out: Xbox, Epic, Ubisoft.** Achievement Labs reads the session out of the Windows apps' memory (Xbox PC app,
launchers); there is no equivalent on a phone. Would need its own login flow and a test account.

**Verified:** Twitch live (login, 170 campaigns, watching), Steam connection/QR/password answer live, Klei endpoints
answer, 36 JVM/Robolectric tests + UI test. **Not yet verified on a real account/phone:** farming cards and hours,
unlocking achievements, receiving a DST gift, background behaviour of 2.0.

### 2026-12-23 — first test on a real phone and account

Worked: installing over 1.x, Twitch login kept, Steam password + approval, library, cards (Counter-Strike 2 running),
Klei sign-in and heartbeats, background. Changed after it: English is the default language; DST stops with the Steam
sign-out; same-phone QR/link sign-in removed (the Steam app ignores the link); weekly DST total read from the Klei
account page instead of counting only our own gifts. Second round: the user reports everything else working. Not
yet reported: a card or gift actually dropping, unlocking an achievement.

### 2026-12-23 — renamed to GameNap

The app is no longer only about Twitch drops. New name, icon (all-white tilted controller, larger than the frame, three
Zs) and package `io.github.c0ffiz.gamenap`. A new package is a new app for Android: it doesn't update TwitchDropsMiner
and can't read its data, so the 1.x settings migration was removed. Done before 2.0.0 was published. In the UI only the
Home title and Settings → About changed.

### 2026-12-24 — 2.0.1: Steam reconnect loop

Reported from the phone a day after 2.0.0: with nothing to farm, Steam connected and dropped every 2 s for minutes and
then the session was refused. Cause: leaving the app with nothing to farm closed the connection, reopening it connected
again at once, and the late "disconnected" of the first one scheduled a reconnect that killed the second, which produced
another late event, and so on. The scattered flags were replaced by `LinkKeeper` (numbered attempts, one-minute linger,
growing waits) with tests of that exact sequence, checked against the real Steam network.

### 2026-12-24 — 2.1.0: stores, starting with Epic

The user asked for Epic sign-in, automatic claims of the free games and the library, thinking of more stores and more
single games later. Read before writing: Legendary/GameNative (API sign-in, library), free-games-claimer,
epicgames-freegames-node, spin311's extension and three Android WebView ports (claiming). Decisions:
- `Shop` holds what differs between stores; schedule, claiming, notifications and screens are shared.
- Sign-in through Epic's page with the launcher's public client id, like every open source launcher. The API session can
  create the browser session (`/id/exchange`), so claims survive expired cookies and work after a pasted code.
- Claims happen in a WebView with the user's own session and network. The page only confirms free orders; anything else is
  handed to the user with a notification. Captcha solvers and stealth plugins used by other projects were left out.
- No foreground service: JobScheduler wakes the app. 2.0.1 stays the stable release until this is tried on the phone.
- The navigation has fixed tabs now: Stores and Games grow inside, not in the bar.
Not verified here: Epic's real product page and checkout (Cloudflare refuses the sandbox).

### 2026-12-25 — 2.2.0: updates, GOG, store logos

2.1.0 worked on the phone (Epic sign-in and claim), merged to main. Asked next: the store's logo in a grey square beside
each game, and a small window that announces a new version, downloads it and opens the installer.
- The window follows the icon's black-to-grey in both themes, so its button is white as asked.
- PackageInstaller instead of a file intent: no FileProvider, and Android itself checks the signing key.
- GOG came along because the user liked it. Steam's giveaways were left for later: Valve's docs say games owned through a
  Free to Keep package drop no trading cards, and most of what it gives away is add-ons.

GOG's "sign in with Google" was a blank page on the phone (2.1.1 test): its script opens a second window and waits for a
message from it. `StoreActivity` now really opens it. The extra "My account uses Google" button is gone: it came from the
wrong assumption that Google refuses in-app sign-ins, which Epic's page disproved.

### 2026-12-25 — 2.3.0: VALORANT, one drop-down per game

Asked: VALORANT in the Games tab with "all the options" of Statics (closed source; only its Discord changelog was read), and
each game in a drop-down with icon, name and an arrow (up = closed, down = open: the user's choice, not a mistake).
- First version = everything that only reads. Left out for good: instalock, dodging, faked rank/level, hidden names. Statics itself
  turned instalock off after Riot started banning. Candidates for later: loadout editor, live match and party, friends, lineups,
  widgets, more than one account.
- Session by the website's implicit grant and cookies, not the game client's password endpoint (captcha since 2023).
- Test builds go to the user's PC through the temporary branch `claude/test-apk` (APK only) and a helper session with adb.
- First run on the phone with the user's account (over adb, from a helper session): sign-in with Google on Riot's page, shop, night
  market, career, pass, skins and videos all worked. It found a freeze older than this version (two `MainActivity` instances, see
  CLAUDE.md), the 32 px DST icon (now the client's own icon, 256 px) and a history of one match against twenty ranked updates.
- The user asked for the open game and its content to share one background: each open game is a box in its color.

### 2026-12-25 — 2.4.0: many accounts, buying in VALORANT

Asked: more than one account of every platform, organized so each is controlled on its own without switching, with shared libraries
and farming at the same time; the rest of Statics' features; buying with the game's currencies.
- One engine per account instead of teaching engines about accounts: nothing changed inside them, and the first account keeps its files.
- First version of the screens: chips to filter by account and an "All" view. The user didn't like it: now everything is a drop-down per
  account (home, Twitch, Steam, library, inside each game), and Stores has a single "Add account" that asks which store.
- An account whose session ended keeps its place and asks to sign in; it isn't reused for a new one.
- Purchases: day's offers, night market (its own `BonusOfferID`) and accessories. Whole bundles and their items wait for proof of what is charged.

#### What Statics has and GameNap doesn't (its README, changelog 4.00–5.50 and previews, read again after the loadout was done)

Same endpoints we already use, no risk beyond what the app has:
1. Career: filter by mode, summary (record, streak, best agent and map), economy and duels by round, kills on the minimap, round replay,
   stats per agent/weapon/act and per map, rank of past acts with the act triangle, time played, penalties, who queued together.
2. Shop: accessory history, search and counts in past shops, share as a picture (shop, match, rank, loadout), money spent, value by weapon,
   wishes for sprays/cards/buddies, a wish that leaves the list once owned.
3. Widgets (shop, night market, bundle, accessories, rank, last match, pass, balance), quick settings tile, launcher shortcuts per account,
   in-game mail (inbox), event pass.
4. Loadout extras: shuffle by rarity, items not owned yet in the pickers, animated sprays, favorites.
5. Database: agents (abilities, voice lines), maps, weapons, ranks; leaderboard; other players' public profiles; VALORANT news.
Needs a permanent connection while playing (service + battery), and some of it writes to the game session:
6. Live party and match: queue and its timer, invite code, privacy, ready, ranks of the lobby, attack/defense side, server and ping,
   custom game, wished skins worn in the lobby, "match found" and "match finished" notices, presets per map.
7. Friends and whispers (XMPP), requests, invites, "friend online" notices.
Its author gave up on buying in the app ("failure on their side", 2026-06-01): GameNap has it.
Ideas that aren't in Statics: one wish list for all accounts, the pace needed to finish the pass, Steam's free-to-keep games.
Left out on purpose: agent lock-in, dodge/quit, spoofed rank/level/presence, hidden names, "deranker" labels, win prediction (Riot bans or
exposes other people). Also out: Statics Social and global chat (need a server), lineups copied from tracker.gg (not ours to copy; linking is fine),
Wear OS, console.
- On the phone with real accounts: the second Epic account signed in, and a giveaway was claimed for it on its own. The first real order (an
  accessory, in the second VALORANT account) was accepted and then FAILED with nothing charged: it lacked the price. With the price in the order, the user bought
  an accessory in the app and it worked. Skins and the night market use the shorter order and haven't been bought for real yet.

#### The loadout (also in 2.4.0)

- The first tab that changes something besides money: one "Equip" per sheet, nothing is sent while choosing, and "Undo" goes back one step.
- Tried on the phone with both real accounts: every weapon, buddy and color shows; one expression was changed and undone, and the rest stayed as it was.
- Left for later: presets per map (needs the live match, item 6 above), level borders, favorites ("random favorite" is shown if worn, not offered).
- The same test's logs showed that GOG answers 201 to a new claim: 2.3.0 took it for an error, though the game was claimed.

### 2027-01-01 — 2.6.1: DST pauses while the game is open

- The user's game kept losing its Klei session from Thursday 18:40 (Brasília) on, and the caves ended in a black screen. Cause: Klei keeps one
  session per account, and `DstEngine.login()` (`LoginViaSteam`) ended the game's within 6 minutes, every time. The game's own logs match the
  6 minute signals in 28 out of 28 intervals. Opening a second copy of the game does the same to the first, so it is Klei's rule, not the app's request.
- Now `DstEngine` asks `TicketSource.openElsewhere(322330)` before anything that talks to Klei: Steam's `PlayingSessionState` says what the account
  plays on other devices, and arrives a moment after signing in, so the first question waits up to 5 s. Status `game_open`; MinerApp pokes it when the game closes.
- Not seen yet on the phone with the real game.
