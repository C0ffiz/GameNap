"""
Offline tests for the multi-drop / per-campaign pause / game exclusion logic.

Run from the repository root:  python -m pytest tests/ -q
"""
import os
import sys
import tempfile
from datetime import datetime, timedelta, timezone
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
os.environ.setdefault("TDM_DATA_DIR", tempfile.mkdtemp(prefix="tdm-test-"))

from core.channel import Channel, Stream  # noqa: E402
from core.constants import State  # noqa: E402
from core.inventory import DropsCampaign  # noqa: E402
from core.settings import Settings  # noqa: E402
from core.twitch_client import TwitchClient  # noqa: E402

NOW = datetime.now(timezone.utc)


def _iso(dt):
    return dt.strftime("%Y-%m-%dT%H:%M:%SZ")


def _campaign(cid, game_id, game, *, linked=True, start_days=-1, minutes=(60,)):
    return {
        "id": cid, "name": f"Campaign {cid}", "status": "ACTIVE",
        "game": {"id": str(game_id), "displayName": game, "boxArtURL": ""},
        "self": {"isAccountConnected": linked}, "accountLinkURL": "",
        "startAt": _iso(NOW + timedelta(days=start_days)), "endAt": _iso(NOW + timedelta(days=3)),
        "allow": {"channels": None, "isEnabled": False},
        "timeBasedDrops": [
            {
                "id": f"{cid}-{i}", "name": f"Reward {cid}-{i}",
                "benefitEdges": [{"benefit": {"id": f"b-{cid}-{i}", "name": f"Reward {cid}-{i}",
                                              "distributionType": "DIRECT_ENTITLEMENT", "imageAssetURL": ""}}],
                "startAt": _iso(NOW + timedelta(days=start_days)), "endAt": _iso(NOW + timedelta(days=3)),
                "requiredMinutesWatched": m,
                "self": {"currentMinutesWatched": 10, "dropInstanceID": None, "isClaimed": False},
                "preconditionDrops": [],
            }
            for i, m in enumerate(minutes)
        ],
    }


def _client():
    settings = Settings()
    settings.paused_campaigns = set()
    settings.exclude = set()
    events = {}
    tc = TwitchClient(settings, callbacks={"on_drops": lambda drops: events.setdefault("drops", []).append(drops)})
    tc.inventory = [
        DropsCampaign(tc, _campaign("a", 1, "Game One", minutes=(60, 120)), {}),
        DropsCampaign(tc, _campaign("b", 1, "Game One", minutes=(30,)), {}),
        DropsCampaign(tc, _campaign("c", 2, "Game Two"), {}),
        DropsCampaign(tc, _campaign("d", 1, "Game One", linked=False), {}),
        DropsCampaign(tc, _campaign("e", 1, "Game One", start_days=1), {}),  # upcoming
    ]
    tc._campaigns = {c.id: c for c in tc.inventory}
    tc.wanted_games = [tc.inventory[0].game, tc.inventory[2].game]
    channel = Channel(tc, id=1, login="streamer", display_name="Streamer")
    channel._stream = Stream(channel, id=10, game={"id": "1", "displayName": "Game One"}, viewers=5, title="t")
    channel._stream.drops_enabled = True
    return tc, channel, events


def test_several_campaigns_progress_on_one_channel():
    tc, channel, _ = _client()
    drops = tc.get_active_drops(channel)
    # linked + active campaigns of the channel's game: a and b (not c: other game,
    # not d: unlinked, not e: upcoming)
    assert sorted(d.campaign.id for d in drops) == ["a", "b"]
    assert tc.can_watch(channel)


def test_paused_campaign_is_not_mined():
    tc, channel, _ = _client()
    tc.settings.paused_campaigns = {"b"}
    assert [d.campaign.id for d in tc.get_active_drops(channel)] == ["a"]
    assert tc.get_active_campaign(channel).id == "a"
    tc.settings.paused_campaigns = {"a", "b"}
    assert tc.get_active_drops(channel) == []
    assert not tc.can_watch(channel)  # nothing left to mine on this channel


def test_set_campaign_paused_updates_settings_and_requests_reload():
    tc, channel, events = _client()
    tc.watching_channel.set(channel)
    tc._running = True
    tc.state = State.CHANNEL_SWITCH
    tc.set_campaign_paused("a", True)
    assert tc.settings.paused_campaigns == {"a"}
    assert tc.state is State.GAMES_UPDATE
    assert [d.campaign.id for d in events["drops"][-1]] == ["b"]
    tc.set_campaign_paused("a", False)
    assert tc.settings.paused_campaigns == set()


def test_channel_updates_are_coalesced():
    import asyncio

    async def main():
        calls = []
        tc = TwitchClient(Settings(), callbacks={"on_channels": lambda chs: calls.append(len(chs))})
        for _ in range(50):  # e.g. 50 channels added while gathering
            tc.update_channels()
        assert calls == []
        await asyncio.sleep(1.1)
        assert len(calls) == 1

    asyncio.run(main())
