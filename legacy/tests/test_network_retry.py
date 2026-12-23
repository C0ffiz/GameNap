"""
Offline tests for TwitchClient.request() / gql_request() retry behaviour.

Run from the repository root:  python -m pytest tests/ -q
A local aiohttp server simulates the failures seen on devices (dropped
connections, 5xx answers, transient GQL errors); no Twitch access needed.
"""
import asyncio
import os
import sys
import tempfile
from pathlib import Path

import pytest
from aiohttp import web

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
os.environ.setdefault("TDM_DATA_DIR", tempfile.mkdtemp(prefix="tdm-test-"))

import core.twitch_client as tc_module  # noqa: E402
from core.settings import Settings  # noqa: E402
from core.twitch_client import TwitchClient  # noqa: E402
from core.exceptions import GQLException, RequestException  # noqa: E402


@pytest.fixture(autouse=True)
def fast_backoff(monkeypatch):
    """Make the exponential back-off near-instant so the tests run quickly."""
    real = tc_module.ExponentialBackoff

    class FastBackoff(real):
        def __next__(self):
            super().__next__()
            return 0.01

    monkeypatch.setattr(tc_module, "ExponentialBackoff", FastBackoff)


async def _serve(handler):
    app = web.Application()
    app.router.add_route("*", "/{tail:.*}", handler)
    runner = web.AppRunner(app)
    await runner.setup()
    site = web.TCPSite(runner, "127.0.0.1", 0)
    await site.start()
    port = site._server.sockets[0].getsockname()[1]
    return runner, f"http://127.0.0.1:{port}"


def _client() -> TwitchClient:
    return TwitchClient(Settings(), callbacks={})


def test_request_retries_dropped_connection():
    async def main():
        calls = {"n": 0}

        async def handler(request):
            calls["n"] += 1
            if calls["n"] < 3:
                # abort the TCP connection mid-request -> ServerDisconnectedError client side
                request.transport.close()
                await asyncio.sleep(0.05)
                return web.Response(text="never sent")
            return web.Response(text="ok")

        runner, base = await _serve(handler)
        client = _client()
        try:
            async with client.request("GET", f"{base}/x") as resp:
                assert resp.status == 200
                assert await resp.text() == "ok"
        finally:
            await client.close_session()
            await runner.cleanup()
        assert calls["n"] == 3

    asyncio.run(main())


def test_request_retries_5xx():
    async def main():
        calls = {"n": 0}

        async def handler(request):
            calls["n"] += 1
            return web.Response(status=503 if calls["n"] == 1 else 200, text="body")

        runner, base = await _serve(handler)
        client = _client()
        try:
            async with client.request("GET", f"{base}/x") as resp:
                assert resp.status == 200
        finally:
            await client.close_session()
            await runner.cleanup()
        assert calls["n"] == 2

    asyncio.run(main())


def test_request_aborts_when_stopping():
    async def main():
        async def handler(request):
            request.transport.close()
            await asyncio.sleep(0.05)
            return web.Response(text="never sent")

        runner, base = await _serve(handler)
        client = _client()
        client._stop_event.set()  # stop() was called
        try:
            with pytest.raises(RequestException):
                async with client.request("GET", f"{base}/x"):
                    pass
        finally:
            await client.close_session()
            await runner.cleanup()

    asyncio.run(main())


def test_gql_retries_transient_errors_and_raises_real_ones(monkeypatch):
    async def main():
        answers = [
            {"errors": [{"message": "service timeout"}], "data": None},
            {"data": {"ok": True}},
            {"errors": [{"message": "something is broken"}], "data": None},
        ]

        async def handler(request):
            return web.json_response(answers.pop(0))

        runner, base = await _serve(handler)
        monkeypatch.setattr(tc_module, "GQL_URL", f"{base}/gql")
        client = _client()
        try:
            op = {"operationName": "Test", "extensions": {}}
            assert await client.gql_request(op) == {"data": {"ok": True}}
            with pytest.raises(GQLException):
                await client.gql_request(op)
        finally:
            await client.close_session()
            await runner.cleanup()

    asyncio.run(main())
