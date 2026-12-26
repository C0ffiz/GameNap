# GameNap — notes for Claude

Formerly TwitchDropsMiner-Android (package `io.github.c0ffiz.twitchdropsminer` up to 1.x; now `io.github.c0ffiz.gamenap`).

Farms Twitch drops, Steam cards/hours/achievements and Don't Starve Together (DST) gifts, claims the free games of Epic and GOG and reads VALORANT accounts (shop, rank, matches, pass, skins) on a phone.
Kotlin/JVM engine + web UI in a WebView + thin Android shell. No native code: the same bytecode runs on
a computer and on the phone, so almost everything can be tested here without a device.

What comes next, in order, with the facts already collected: `docs/PLAN.md` (keep its boxes up to date).

## Fast loop

```bash
tools/dev.sh test          # everything: UI ~2 s, engine + Android shell ~20 s after a change
tools/dev.sh ui            # after touching only ui/ ; look at .dev/preview/*.png
tools/dev.sh claim         # only epic-claim.js, against stand-ins of Epic's pages
tools/dev.sh run --data /tmp/x --minutes 1    # real engine against the real services, headless
tools/dev.sh apk release   # signed APK in dist/ (needs ANDROID_KEYSTORE_FILE/_PASSWORD, ANDROID_KEY_ALIAS/_PASSWORD)
```
Test here, on a real account when one is available, before asking the user to try it on the phone.
Send APKs with SendUserFile.
With the user's PC connected (`claude remote-control`), a helper session there can install with adb, take screenshots and read logcat:
ask before uploading APKs anywhere, and never let it read or send tokens, names or messages.

## Layout

- `core/` — engine, plain JVM (no Android imports). `MinerApp.kt` = facade: `call(method, args)` for UI
  commands, `snapshot(topic)` for state; `reconcile()` starts/stops engines to match `Settings`.
  - `twitch/TwitchEngine.kt` stage machine (INVENTORY→GAMES→CLEANUP→CHANNELS→SWITCH), `Model.kt` drop rules,
    `Gql.kt` persisted queries, `PubSub.kt`, `Login.kt`.
  - `steam/LinkKeeper.kt` decides when to connect, wait, linger or close; nothing else may. `steam/SteamEngine.kt` login, farming (`Plan.choose` is the pure decision), achievements;
    `SteamHandlers.kt` raw protocol messages; `SteamWeb.kt` badge pages (the only scraping).
  - `dst/DstEngine.kt` Klei heartbeat. Gets Steam auth tickets through `TicketSource`.
  - `valorant/` `RiotSession` (one-hour tokens, renewed with the WebView's cookies), `ValorantCatalog` (names and pictures from
    valorant-api.com, one JSON per game version and language), `ValorantEngine` (what the screens show; visits once a day, after the shop changes), `Arsenal` (pure changes to the loadout's JSON), `Career`/`Penalties` (pure
    readers), `Live` (party, queue, agent select and match: polls Riot's `glz` servers), `Chat` (friends over XMPP). The last two run only while their screen is
    open (`watchLive` in app.js) or a setting asks for the background (`Settings.valorant.live`/`.friends`).
  - `stores/` shops that give games away. `StoresEngine` visits every signed-in `Shop` (6 h, or when the next offer
    starts), `Claimer` drives one claim on a `Page`, `EpicShop`/`GogShop` are the shops, `Session` their OAuth tokens;
    `resources/*-claim.js` run in the store's page. **New store** = a `Shop` + its script, listed in `MinerApp`, in
    `SHOPS` (ui/app.js) and `LOGOS` (ui/lib.js), plus a `shop_what_X` text.
    **New game** (like DST, VALORANT) = its own package + an entry in `GAMES`, `gamesPage` and `gameBadge` (ui/app.js): one drop-down per game.
  - `Updates.kt` looks for a newer GitHub release while on screen, downloads and verifies its APK; `AppUpdate.kt` (app/)
    hands it to Android's installer. The window's text is the release's, which CI takes from `CHANGELOG.md`.
- `ui/` — no framework, no build step. `lib.js` (`html` escapes every value, `patch` updates the DOM in place,
  `engine` bridge), `app.js` screens, `i18n.js` pt-BR + en (add both), `style.css`.
- `app/` — `MinerApplication` owns the `MinerApp`; `MainActivity` WebView + `window.Native`; `MinerService` only
  keeps the process alive; `TwitchLoginActivity`; `KeystoreSecrets`; `StorePages.kt` = the shops' web pages: hidden
  (on a private virtual display, so animations run), on screen (`StoreActivity`) and the wake-ups (`StoreVisitService`); `Widgets.kt` = home screen
  widgets, quick settings button and icon shortcuts of VALORANT, drawn from the engine's snapshot (`valorantGlance`).
- `dev/` — desktop server: same UI over HTTP + SSE.
- `tools/make_icon.mjs` — draws the icon (launcher, themed, status bar, splash, docs/icon.png). Edit it, not the images.
- `legacy/` — the 1.x Python/Kivy app, for reference only. Not built.

**Accounts** (`Accounts.kt`): each service has `Seats`, one engine per account with its own `AccountHost` (secrets, folder, settings). Engines don't
know about each other. The first account has no number and keeps the original names; others are `@2`, `@3`… in topics (`steam@2`), secrets,
shops (`epic@2`), folders (`accounts/steam-2`) and WebView profiles (`Profiles.kt`). UI commands carry `account` (never use that name for anything else).
In `app.js`, `ALL` has every snapshot and `S` only the account in `scope`: draw or act as another with `within("steam@2", …)` or a `data-acc` attribute
(after an `await`, go back with `keep()`). `ui` fields listed in `OWN` are per account too: several can be open, each on its own tab.
`fold(key, …)` is every drop-down (arrow up = closed, down = open, the user's choice); what is open is saved in `Settings.open`.

Rules: every engine runs on `MinerApp.scope`'s single-threaded dispatcher (no locks; never block it, use
`io {}`/suspend). After changing state call `host.touch(topic)`. A new field in a snapshot goes into
`tools/ui_sample.mjs` too (AppTest compares them). The WebView has a native bridge: never insert unescaped
text (`raw()` only for constants).

A test that fails only on GitHub: repeat it here with little CPU (`taskset -c 0`, several at once) before calling it flaky.

## Live tests

- Twitch: `tools/dev.sh run --data DIR`; login = the `#access_token=` redirect URL. With an environment network secret (`Authorization: OAuth <token>` for gql/id.twitch.tv) use
  `--proxy-token`. Expected in ~6 s: "N campaigns" → "watching X". Video CDN hosts (`*.ttvnw.net`) are blocked in
  the sandbox: watch requests fail, progress comes from GQL.
- Steam: don't try to sign in from a cloud session (approval fails: the login comes from another country, and s.team
  links do nothing). Here you can only check connection, QR and the "wrong password" answer. For the rest ask the user
  to paste the report of Settings → Self-test (`diagnose`, `Diagnostics.kt`) or the logs.
- Epic: the list of free games and the API's answers to bad codes work from here. The store and sign-in pages don't
  (Cloudflare refuses the sandbox; don't work around it): ask for the self-test report, which says what the page showed.
- GOG: front page, sign-in page, signed-out answers and `gog-claim.js` work from here; Google's own page doesn't.
- `api.github.com` refuses the repository's new name from cloud sessions: use the old one to look at releases.
- VALORANT: catalogue and signed-out answers work from here (`curl -X POST localhost:8787/api/valorant.skins` on the dev server);
  shop, rank and matches need the user's sign-in on the phone.
- Never ask for tokens or passwords in chat; keep login data outside the repo (`--data` in the scratchpad).

## Pitfalls

Twitch
- Keep the ANDROID_APP client id: its device-code login is dead ("invalid client"), SMARTBOX tokens get
  `dropCampaigns: null`, WEB fails integrity. Login = website implicit grant; accept any `*.twitch.tv` host.
- "PersistedQueryNotFound" = hashes drifted: compare `Op` in `Gql.kt` with upstream DevilXD `constants.py`.
- One stream at a time per account, but it counts for every eligible campaign.

Steam
- JavaSteam 1.8.0's default websocket (ktor) ignores proxies: we plug `OkHttpWebSocketConnection` and exclude ktor.
- Its `pollingWaitForResult` asks every 5 ms (not 5 s): we poll ourselves in `signIn`. Steam also drops clients that
  haven't logged on after ~65 s ("TryAnotherCM"), so a sign-in (`SignIn`) outlives the connection and resumes.
- Connection events arrive late: 2.0.0 took the old connection's "disconnected" for the new one's and reconnected every
  2 s until Steam rejected the session. `LinkKeeper` numbers each attempt and ignores stale news; waits only reset after
  a minute online. Watch "N connections since the app started" in the self-test report.
  Its orders to open and close go through one queue: as separate coroutines, a late close dropped the new connection.
- A refused saved sign-in (InvalidPassword) may be temporary: the token is dropped only after refusals for 2+ minutes.
  Token renewal cancels the old token, so it is only asked for near expiry.
- Its `SteamAuthTicket` waits for a job id Steam no longer echoes: use our `TicketHandler` (matches by CRC).
- Steam only stores achievements of a game it believes is running (`setAchievements` plays it for a moment).
- Cards drop with ONE game running and, for restricted accounts, only after 2 h of play.
- Android's built-in "BC" crypto provider lacks RSA: `MinerApplication` replaces it with the full BouncyCastle.
- The CM list changes and often uses ports 27015-27050, blocked on some networks: after a failed connect we pick a
  `:443` server. The sandbox allows only some `cmp*` hosts, so a few "connection lost" lines before connecting are normal.
- Login QR codes rotate every ~20 s and only work with the scanner inside the Steam app. Opening their `s.team` link
  (tap, camera, Google Lens) opens the app and does nothing, so on the same phone the way in is password +
  approval (we open the Steam app right after the password). Steam's own login page has no app link for the QR either.

DST
- The API never tells the weekly total; `accounts.klei.com/account/transactions` does ("Don't Starve Together … 8 / 8"),
  including gifts earned in the game. It is a script-built page behind "sign in through Steam" (OAuth), so the phone reads
  its text in a WebView: `KleiActivity` connects once, `KleiPage.read` refreshes off-screen, `KleiAccount.parse` parses.
- User-Agent must carry the current game build (from `dstbuilds/builds.json`). `Tick` uses the field `Token`,
  the other endpoints `ClientToken`; `SetItemOpened` needs `ItemID` exactly. Unopened boxes block new gifts.

Stores
- Never confirm anything but the button the store labels as free ("Add to library"); "Place order"/"Pay" are paid orders.
  Captchas, terms, age and PIN screens belong to the user: report `user:X`, never solve or skip them.
- Orders start at the product page's "Get"; the bare `/purchase` URL fails in the current store. The checkout is an
  iframe of the same site. Press each button once: a second press during the animation cancels the order.
- Epic's pages follow the account's language, even with `?lang=en-US`: `WORDS` has six languages.
- Holiday gifts share one namespace (`d5241c76…`) and may have the text `[]` as slug: `key` stays empty for them.
- An Epic account that never used the launcher's sign-in gets `corrective_action_required` (privacy policy, EULA) instead of a code: `NeedsConsent`
  asks the user on screen, then `agree` records it. Never accept for them.
- Each refresh cancels the previous refresh token: only `EpicShop.access()` may refresh (mutex), and it is saved at once.
- More accounts need WebView profiles (`Profiles.separate`): with one cookie jar the second sign-in replaces the first.
- Google sign-in works inside the WebView. GOG opens it (and Steam, Discord, Xbox) with `window.open` and waits for a
  `postMessage` from that window: `StoreActivity.allowWindows` shows it over the page. One WebView alone = blank screen
  (Minigalaxy does the same since 2022; Heroic has used the same sign-in address since then: look there if it breaks).
- GOG claims with one GET (`/giveaway/claim`, 201 or 200 with `{}` = done) from a signed-in gog.com page; the API's tokens can't do it.
  An invalid API session gets a 302 to the sign-in page (HTML, status 200 after redirects), not a 401.
- The reference projects are GPL/AGPL: learn facts from them, don't copy code.

Valorant
- Orders (`ValorantEngine.buy`): only from the user's confirmation, at the price they saw, sent once (`Http.request(once = true)`: OkHttp repeats a
  request by itself when a connection breaks; the test caught it paying three times). Never place one to test: it spends real money.
  Accessories also need `PurchasePrice` (`{credits: price}`): without it Riot accepts the order and then fails it, without a reason. Learned from
  Cookie12734/valorant-daily-drop, which copied the game client's order. Bundle items aren't for sale here: their offer id is the same with and without the discount, so the price charged is unknown.
- Loadout (`dress`): read it again, change only our fields, send the whole document back (unknown fields must survive) and check that it stayed.
  A buddy is a copy (`InstanceID`): one copy, one gun. Path v3; v2 is gone. Tests on a real account must be undone right after.
- The web sign-in's token does mail, party, chat and penalties, but gets 403 from the game's settings. Those answer to a token asked as `client_id=riot-client` with the
  same cookies (`RiotSession.settings`, checked on a phone): only for accounts whose owner allowed it (`Settings.valorant.aim`), and only for the crosshairs.
  `GameSettings`: the document holds keys and sensitivity too, so read it fresh, change only the crosshair text, keep a copy, check that it stayed. The game (its
  `ShooterGame.log`, 2026-12-26) reads the document only when it starts, and writes its copy in memory every time its Settings screen closes, not when it quits: with the
  game open, `watchAim` puts the crosshair back until the game closes. The crosshair in use is there twice: in the list and field by field (`CrosshairInnerLinesLineLength`…,
  without those with their usual value), and the screen follows the fields: change both (`Kept.wearing`).
  The list may stay behind the screen, so the one in use is read from the fields (`Kept.shown`) before another takes its place. A plain color that isn't one of the game's eight becomes white.
  All 68 field names were proven: the game loaded and saved them back unchanged. 15 crosshairs at most. The outline's color exists only there, not in the crosshair codes.
- Chat: the token goes only to a `*.riotgames.com` server whose certificate matches (`endpointIdentificationAlgorithm`). While connected, friends see the account online.
- `CatalogData.NOW` goes up whenever the catalogue keeps something new, or phones keep the old file.
- Buying, the loadout, the party, friends, crosshairs and deleting mail are the only writes, each from a tap. Riot bans accounts for instalock and stream-sniping tools (patch 13.05), so never add agent locking, leaving
  matches, faked ranks/titles or names of players who hide them. The account's owner decides anything beyond reading.
- Riot goes on telling of a session (`/session/v1/sessions`) with the game closed: a party (`/parties/v1/players`) is what says it is open.
- Riot's answer (`playvalorant.com/opt_in#access_token=…`) is on the address for a moment: `StoreActivity` takes it from the navigation callbacks.
- Renewal needs "Stay signed in" ticked, and the `Set-Cookie` of every renewal written back, or the next one fails.
- A stale token is 400 `BAD_CLAIMS`, not 401. Several requests may see it at once: only the first drops the token.
- br/latam accounts live on shard `na`. The shop changes at 00:00 UTC; the visit waits 2–12 minutes more.
- Prices outside the shop are estimates by tier (`≈`). Ranks before Ascendant (June 2022) are 3 tiers higher today.
- The match history may list fewer games than the ranked updates, and old games lose their details: `readCareer` joins both
  lists and keeps map, date and RR of the rest (`partial`).

Android / build
- A new `MainActivity` may start before the old one stops: only the owner of `MinerApp.listener` clears it (the screen froze otherwise).
- Language: English by default, chosen in the app (`Settings.language`), not the phone's. Notifications use `localized`.
- No `<select>` in the UI; use `seg()` or chips.
- Service type is `specialUse`: `dataSync` is killed after 6 h/day on Android 15+. targetSdk 35 = edge-to-edge
  (insets handled in the activities); 36 would also drop `onBackPressed`.
- R8 is off on purpose (protobuf/JavaSteam reflection, APK ~10 MB anyway). minSdk 24 relies on core library desugaring.
- Maven Central answers false 404s from cloud sessions under parallel downloads: Google's mirror comes first.
- Robolectric (Android 7/10/15) covers the shell; there is no emulator here (no /dev/kvm).

## Release

- Every version needs its section in `CHANGELOG.md`, in English and Portuguese, up to 5 short lines (`UpdatesTest`).
  To try the update window, build with `-Papp.version=<lower than the next release>`.
- Bump `app.version` in `gradle.properties`; tag `vX.Y.Z` must match. CI publishes `GameNap-X.Y.Z.apk`.
- Same package id, same key, higher versionCode in every release, or updates won't install.
- From cloud sessions tags/releases can't be created: the user does it in the GitHub UI.
