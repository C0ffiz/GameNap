<p align="center"><img src="docs/icon.png" width="128" alt="GameNap icon: a white controller sleeping"></p>
<h1 align="center">GameNap</h1>
<p align="center">Your games' rewards while you nap.</p>
<p align="center">
  <a href="https://github.com/C0ffiz/GameNap/actions/workflows/build-android.yml"><img src="https://github.com/C0ffiz/GameNap/actions/workflows/build-android.yml/badge.svg" alt="Build"></a>
  <a href="https://github.com/C0ffiz/GameNap/releases/latest"><img src="https://img.shields.io/github/v/release/C0ffiz/GameNap?label=latest" alt="Latest release"></a>
  <img src="https://img.shields.io/badge/Android-7.0%2B-3ddc84" alt="Android 7.0 or newer">
</p>

Farms Twitch drops, Steam trading cards, Steam hours and Don't Starve Together gifts, claims the free games of the Epic Games Store and GOG, and watches your VALORANT shop, on your Android phone, in the background, with the screen off and no PC on.

Formerly TwitchDropsMiner for Android.

![Home, Twitch, Steam and Don't Starve Together screens](docs/screens.webp)

## What it does

**Twitch drops**: picks a live channel, counts the minutes and claims the drops. One channel counts for every campaign it is eligible for. Priority and ignore lists, pause per campaign, filters, account-linking shortcut.

**Steam** (connects straight to the Steam network, like the PC client)
- **Trading cards**: finds the games with drops left, runs those under 2 hours together, then farms one by one.
- **Hours**: up to 32 games at once, plus a custom game name on your profile and a sleep timer.
- **Achievements**: see, unlock or lock them, or queue them to unlock one at a time at random intervals. Achievements protected by the game's own servers are read-only.
- Pauses by itself while you play on another device. Appear invisible, online or offline.

**Don't Starve Together**: collects the 8 weekly timed gifts and the daily one without opening (or installing) the game. The Steam account must own it. Connect your Klei account to see the real weekly total, including gifts earned by playing. Pauses by itself while the game is open on your PC.

**VALORANT**: your daily shop, night market, bundles, accessories and wallet; a full career with every round on the map, the region's leaderboard, battle pass, loadout with presets, a crosshair editor that sends to the game (even with two colors), in-game mail and penalties. Wish for an item and get a notification the day it shows up on any of your accounts. You can buy from the shop with your balance: nothing is ordered before you confirm the price. With the game open on the PC, follow the party, the queue and the match, and talk to friends. No agent locking, no hidden names, nothing faked.

**Epic Games Store and GOG**: claims the free games for you and shows your library. The app opens the game's page out of sight, presses the buttons and confirms the order only when the store itself says it is free. If the store asks for a captcha, new terms or your age, you get a notification and finish on its own page. Needs no permanent service: it wakes up a few times a day.

**Many accounts**: add as many as you want of each service. They all work at the same time. Every platform, game and library has a drop-down per account, with its own switch, settings and nickname.

**Updates itself**: when a new version is published here, the app shows what changed, downloads it and opens Android's installer.

English and Portuguese, dark and light.

## Install

Download `GameNap-<version>.apk` from [Releases](https://github.com/C0ffiz/GameNap/releases/latest) and open it (Android 7.0+). When the app asks, allow it to run without battery restrictions.

Coming from TwitchDropsMiner (1.x)? GameNap is a separate app: install it, sign in, then uninstall the old one so both don't farm at the same time.

## Your accounts

- Twitch login happens on Twitch's page; the app only receives the access token.
- Steam login uses your password, encrypted for Steam and never stored, plus approval in the Steam app; or a QR code scanned with the Steam app on another phone.
- Epic, GOG and Riot logins happen on their own pages, including the ones through Google, Steam, Discord or Xbox.
- Tokens are encrypted with the phone's Keystore. They are sent to nobody but Twitch, Steam, Klei, Epic, GOG and Riot. GitHub is asked for new versions, and valorant-api.com for the names and pictures of VALORANT items, without any account data.

**Risks:** farming hours, cards and gifts, changing achievements, claiming games and reading accounts with an app may be against the terms of Steam, Twitch, Klei, Epic, GOG and Riot (the VALORANT part uses the game's own endpoints, which Riot has not opened to apps). Use it at your own risk, and stop everything before playing on VAC-secured servers.

## Build and develop

JDK 17+ and Node; `tools/dev.sh setup` installs the Android SDK parts.

```bash
tools/dev.sh test         # UI, engine and Android tests
tools/dev.sh run          # the real app on http://localhost:8787, no phone needed
tools/dev.sh apk          # debug APK in dist/
```

`core/` is the engine (Kotlin, runs on any JVM), `ui/` the screens (HTML/CSS/JS), `app/` the Android shell, `dev/` the desktop server. The 1.x Python/Kivy app is kept in `legacy/`. Details in [CLAUDE.md](CLAUDE.md).

## Credits

VALORANT session and formats learned from [ValoStax](https://github.com/sapph1rer/ValoStax) and [valorant-api-docs](https://github.com/techchrism/valorant-api-docs) (MIT); crosshair codes and friends' chat from [ValoUtils](https://github.com/windowsedd/ValoUtils) and [valorant-api](https://github.com/windowsedd/valorant-api) (MIT); item names and pictures from [valorant-api.com](https://valorant-api.com). GameNap isn't endorsed by Riot Games.

Twitch engine ported from [DevilXD/TwitchDropsMiner](https://github.com/DevilXD/TwitchDropsMiner) (MIT). Steam through [JavaSteam](https://github.com/Longi94/JavaSteam) (MIT), a port of [SteamKit](https://github.com/SteamRE/SteamKit). DST protocol documented by [oddstab/dst-gift-bot](https://github.com/oddstab/dst-gift-bot) (MIT). Ideas from [NextSAM](https://github.com/wn0t/NextSAM), [Achievement Labs](https://github.com/Achievement-Labs/achievement-labs) and [Idle Daddy](https://github.com/LossyDragon/UpdogFarmer). How Epic works was learned from [Legendary](https://github.com/legendary-gl/legendary), [free-games-claimer](https://github.com/vogler/free-games-claimer), [epic-free-games-claim](https://github.com/spin311/epic-free-games-claim) and [epicgames-freegames-node](https://github.com/claabs/epicgames-freegames-node). Store logos from [Simple Icons](https://simpleicons.org) (CC0); the brands belong to their owners.
