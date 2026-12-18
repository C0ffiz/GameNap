"""
Render the app's screens on a desktop with sample data (no network, no login)
and save screenshots — a quick way to check UI changes without a device.

    xvfb-run -s "-screen 0 1280x2000x24" python tools/ui_preview.py [out_dir]

Needs Kivy, KivyMD (same commit as buildozer.spec) and the other app
requirements installed in the current Python environment.
"""
from __future__ import annotations

import os
import sys
import tempfile
from datetime import datetime, timedelta, timezone
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(REPO_ROOT))
os.environ["TDM_DATA_DIR"] = tempfile.mkdtemp(prefix="tdm-preview-")
os.environ.setdefault("KIVY_NO_ARGS", "1")
OUT = Path(sys.argv[1] if len(sys.argv) > 1 else REPO_ROOT / ".tdm-dev" / "preview")
OUT.mkdir(parents=True, exist_ok=True)

from kivy.config import Config  # noqa: E402
Config.set("graphics", "width", "412")
Config.set("graphics", "height", "915")

from kivy.clock import Clock  # noqa: E402
from kivy.core.window import Window  # noqa: E402

import main as app_main  # noqa: E402
from core.channel import Channel, Stream  # noqa: E402
from core.inventory import DropsCampaign  # noqa: E402

NOW = datetime.now(timezone.utc)


def iso(dt: datetime) -> str:
    return dt.strftime("%Y-%m-%dT%H:%M:%SZ")


def sample_campaign(cid, name, game_id, game, *, linked=True, start=-2, end=5, drops=()):
    return {
        "id": cid, "name": name, "status": "ACTIVE",
        "game": {"id": str(game_id), "displayName": game, "slug": game.lower().replace(" ", "-"),
                 "boxArtURL": f"https://static-cdn.jtvnw.net/ttv-boxart/{game_id}-285x380.jpg"},
        "self": {"isAccountConnected": linked},
        "accountLinkURL": "https://www.twitch.tv/drops/campaigns",
        "startAt": iso(NOW + timedelta(days=start)), "endAt": iso(NOW + timedelta(days=end)),
        "allow": {"channels": None, "isEnabled": False},
        "timeBasedDrops": [
            {
                "id": f"{cid}-d{i}", "name": reward,
                "benefitEdges": [{"benefit": {
                    "id": f"{cid}-b{i}", "name": reward, "distributionType": "DIRECT_ENTITLEMENT",
                    "imageAssetURL": "",
                }}],
                "startAt": iso(NOW + timedelta(days=start)), "endAt": iso(NOW + timedelta(days=end)),
                "requiredMinutesWatched": minutes,
                "self": {"currentMinutesWatched": watched, "dropInstanceID": None, "isClaimed": claimed},
                "preconditionDrops": [{"id": f"{cid}-d{i-1}"}] if locked else [],
            }
            for i, (reward, minutes, watched, claimed, locked) in enumerate(drops)
        ],
    }


EXTRA = int(os.environ.get("TDM_PREVIEW_CAMPAIGNS", "0"))  # stress test: add N campaigns

CAMPAIGNS = [
    sample_campaign("c1", "Winter Event Drops", 1001, "Space Miners", drops=[
        ("Frost Pickaxe Skin", 60, 60, True, False),
        ("Snowflake Emblem", 120, 85, False, False),
        ("Legendary Ice Chest", 240, 85, False, True),
    ]),
    sample_campaign("c2", "Holiday Weapon Charms", 1001, "Space Miners", drops=[
        ("Candy Cane Charm", 90, 40, False, False),
    ]),
    sample_campaign("c3", "Season 12 Rewards", 1002, "Arena Legends", linked=False, drops=[
        ("Victory Banner", 60, 0, False, False), ("Epic Loot Box", 180, 0, False, False),
    ]),
    sample_campaign("c4", "New Year Celebration", 1003, "Kart Racers", start=6, end=14, drops=[
        ("Golden Kart", 120, 0, False, False),
    ]),
]


class PreviewApp(app_main.TwitchDropsMinerApp):
    @property
    def user_data_dir(self):
        return os.environ["TDM_DATA_DIR"]  # fresh settings on every preview run

    def _start_device_login(self):
        pass

    def _start_login_validation(self):
        pass

    def on_start(self):
        tc = self.twitch_client
        self.settings.username = "preview_user"
        extra = [sample_campaign(f"x{i}", f"Campaign {i}", 2000 + i, f"Game {i}", linked=i % 5 == 0,
                                 drops=[("Reward", 60, 0, False, False)] * 3) for i in range(EXTRA)]
        tc.inventory = [DropsCampaign(tc, data, {}) for data in CAMPAIGNS + extra]
        tc._campaigns = {c.id: c for c in tc.inventory}
        game = {"id": "1001", "displayName": "Space Miners"}
        channels = []
        for i, (name, viewers) in enumerate([("StreamerOne", 15230), ("PixelQueen", 3120), ("LateNightOps", 412)]):
            ch = Channel(tc, id=100 + i, login=name.lower(), display_name=name)
            ch._stream = Stream(ch, id=900 + i, game=game, viewers=viewers, title="Drops enabled!")
            ch._stream.drops_enabled = True
            tc.channels[ch.id] = ch
            channels.append(ch)
        offline = Channel(tc, id=200, login="offlinestreamer", display_name="OfflineStreamer")
        tc.channels[offline.id] = offline
        tc.watching_channel.set(channels[0])
        for msg in [
            "Logged in as: preview_user",
            "Fetching inventory...",
            "Loaded 4 campaigns",
            "12:00:01 WARNING: Connection problem (ClientOSError: [Errno 1] [SSL: "
            "APPLICATION_DATA_AFTER_CLOSE_NOTIFY] application data after close notify "
            "(_ssl.c:2706)) for POST https://gql.twitch.tv/gql, retrying in 4s",
            "Watching: streamerone",
        ]:
            self._append_log(msg)
        self.screen_manager.current = "app"
        app_screen = self.screen_manager.get_screen("app")
        app_screen.update_status("Watching: streamerone")
        app_screen.update_channel(channels[0].display_name)
        app_screen.update_drops(tc.get_active_drops())
        app_screen.inventory_tab._expanded.add("c1")
        Clock.schedule_once(lambda dt: self._shoot(0), 1.5)

    STEPS = [
        ("login", lambda app: setattr(app.screen_manager, "current", "login")),
        ("main", lambda app: setattr(app.screen_manager, "current", "app")),
        ("inventory", lambda app: app._timed_inventory()),
        ("inventory_filtered", lambda app: app.screen_manager.get_screen("app").inventory_tab._toggle_filter("linked")),
        ("settings", lambda app: setattr(app.screen_manager.get_screen("app").tab_manager, "current", "settings")),
        ("channels", lambda app: setattr(app.screen_manager, "current", "channels")),
        ("logs", lambda app: setattr(app.screen_manager, "current", "logs")),
    ]

    def _timed_inventory(self):
        import time
        app_screen = self.screen_manager.get_screen("app")
        app_screen.tab_manager.current = "inventory"
        t0 = time.perf_counter()
        app_screen.inventory_tab._inventory = list(self.twitch_client.inventory)
        app_screen.inventory_tab._render()
        print(f"inventory render: {time.perf_counter() - t0:.2f}s for {len(self.twitch_client.inventory)} campaigns", flush=True)

    def _shoot(self, index):
        if index >= len(self.STEPS):
            self.stop()
            return
        name, action = self.STEPS[index]
        if name == "settings":
            self.settings.exclude = {"Arena Legends"}
        action(self)

        def save(dt):
            path = OUT / f"{index:02d}_{name}.png"
            Window.screenshot(name=str(path))
            # Window.screenshot appends a counter: rename to a stable name
            for produced in OUT.glob(f"{index:02d}_{name}*.png"):
                if produced != path:
                    produced.replace(path)
            print("saved", path)
            Clock.schedule_once(lambda dt: self._shoot(index + 1), 0.3)

        Clock.schedule_once(save, 1.2)


if __name__ == "__main__":
    PreviewApp().run()
