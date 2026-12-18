"""
End-to-end test of the mining state machine against a local fake Twitch
(GQL + PubSub websocket), reproducing the device crash: the connection drops
while "Gathering channels..." and the miner must recover and start watching.

Run from the repository root:  python -m pytest tests/ -q
"""
import asyncio
import json
import os
import sys
import tempfile
from datetime import datetime, timedelta, timezone
from pathlib import Path

from aiohttp import web, WSMsgType

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
os.environ.setdefault("TDM_DATA_DIR", tempfile.mkdtemp(prefix="tdm-test-"))

import core.twitch_client as tc_module  # noqa: E402
import core.websocket_client as ws_module  # noqa: E402
import core.channel as channel_module  # noqa: E402
from core.settings import Settings  # noqa: E402
from core.twitch_client import TwitchClient  # noqa: E402

NOW = datetime.now(timezone.utc)


def _iso(dt):
    return dt.strftime("%Y-%m-%dT%H:%M:%SZ")


GAME = {"id": "33214", "displayName": "Test Game", "name": "Test Game", "slug": "test-game",
        "boxArtURL": "https://static-cdn.jtvnw.net/ttv-boxart/33214-285x380.jpg"}
CAMPAIGN = {
    "id": "camp-1", "name": "Test Campaign", "status": "ACTIVE", "game": GAME,
    "self": {"isAccountConnected": True}, "accountLinkURL": "",
    "startAt": _iso(NOW - timedelta(days=1)), "endAt": _iso(NOW + timedelta(days=3)),
    "allow": {"channels": None, "isEnabled": False},
    "timeBasedDrops": [{
        "id": "drop-1", "name": "Test Drop",
        "benefitEdges": [{"benefit": {"id": "ben-1", "name": "Test Reward",
                                      "distributionType": "DIRECT_ENTITLEMENT", "imageAssetURL": ""}}],
        "startAt": _iso(NOW - timedelta(days=1)), "endAt": _iso(NOW + timedelta(days=3)),
        "requiredMinutesWatched": 60,
        "self": {"currentMinutesWatched": 5, "dropInstanceID": None, "isClaimed": False},
        "preconditionDrops": [],
    }],
}


def _stream(i, viewers):
    return {"node": {
        "id": str(5000 + i), "title": "drops!", "viewersCount": viewers, "game": GAME,
        "broadcaster": {"id": str(700 + i), "login": f"streamer{i}", "displayName": f"Streamer{i}"},
    }}


def _gql_answer(op: dict, state: dict):
    name = op.get("operationName")
    state.setdefault("ops", []).append(name)
    if name == "Inventory":
        return {"data": {"currentUser": {"inventory": {
            "dropCampaignsInProgress": [CAMPAIGN], "gameEventDrops": []}}}}
    if name == "ViewerDropsDashboard":
        return {"data": {"currentUser": {"dropCampaigns": [
            {"id": "camp-1", "status": "ACTIVE", "game": GAME}]}}}
    if name == "DropCampaignDetails":
        return {"data": {"user": {"dropCampaign": CAMPAIGN}}}
    if name == "DirectoryPage_Game":
        return {"data": {"game": {"streams": {"edges": [_stream(1, 1500), _stream(2, 300)]}}}}
    if name == "DropCurrentSessionContext":
        return {"data": {"currentUser": {"dropCurrentSession": None}}}
    if name == "PlaybackAccessToken":
        return {"data": {"streamPlaybackAccessToken": {"value": "{}", "signature": "x"}}}
    return {"data": {}}


def test_gathering_channels_survives_dropped_connection(monkeypatch):
    async def main():
        state = {"directory_calls": 0}

        async def gql(request):
            payload = await request.json()
            ops = payload if isinstance(payload, list) else [payload]
            if any(op.get("operationName") == "DirectoryPage_Game" for op in ops):
                state["directory_calls"] += 1
                if state["directory_calls"] == 1:
                    # what the phone hit: the TLS/TCP connection dies mid-request
                    request.transport.close()
                    await asyncio.sleep(0.05)
                    return web.Response(text="never sent")
            answers = [_gql_answer(op, state) for op in ops]
            return web.json_response(answers if isinstance(payload, list) else answers[0])

        async def pubsub(request):
            ws = web.WebSocketResponse()
            await ws.prepare(request)
            async for msg in ws:
                if msg.type is WSMsgType.TEXT:
                    data = json.loads(msg.data)
                    if data["type"] == "PING":
                        await ws.send_json({"type": "PONG"})
                    else:
                        await ws.send_json({"type": "RESPONSE", "nonce": data.get("nonce"), "error": ""})
            return ws

        app = web.Application()
        app.router.add_post("/gql", gql)
        app.router.add_get("/pubsub", pubsub)
        runner = web.AppRunner(app)
        await runner.setup()
        site = web.TCPSite(runner, "127.0.0.1", 0)
        await site.start()
        port = site._server.sockets[0].getsockname()[1]
        monkeypatch.setattr(tc_module, "GQL_URL", f"http://127.0.0.1:{port}/gql")
        monkeypatch.setattr(ws_module, "WS_URL", f"ws://127.0.0.1:{port}/pubsub")

        async def no_stream_url(self):
            return None  # keep the watch loop off the real video CDN
        monkeypatch.setattr(channel_module.Stream, "get_stream_url", no_stream_url)

        statuses = []
        settings = Settings()
        settings.oauth_token = "test-token"
        settings.user_id = 123
        settings.exclude = set()
        client = TwitchClient(settings, callbacks={"on_status": statuses.append})
        client._logged_in.set(True)  # skip id.twitch.tv validation
        miner = asyncio.create_task(client.start())
        try:
            for _ in range(200):
                if any(s.startswith("Watching:") for s in statuses):
                    break
                assert not miner.done(), f"miner exited: {miner}"
                await asyncio.sleep(0.05)
            await asyncio.sleep(0.5)
        finally:
            await client.stop()
            await asyncio.wait_for(miner, timeout=10)
            await runner.cleanup()

        assert "Gathering channels..." in statuses
        assert state["directory_calls"] == 2, "the dropped request must be retried"
        assert any(s.lower() == "watching: streamer1" for s in statuses), statuses
        assert not any(s.startswith("Error") for s in statuses), statuses

    asyncio.run(main())
