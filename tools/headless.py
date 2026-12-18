"""
Headless runner for the mining engine (no Kivy, no Android).

Runs the exact same ``core/`` code the APK ships, against the real Twitch API,
from any desktop / CI / cloud machine. Useful to reproduce and debug engine
problems without building an APK.

Usage (from the repository root):

    python tools/headless.py                 # log in if needed, then mine for 10 minutes
    python tools/headless.py --minutes 30    # mine for 30 minutes
    python tools/headless.py --login-only    # only run the device-code login
    python tools/headless.py --logout        # forget the saved token

State (settings.json with the OAuth token) is kept in ``TDM_DATA_DIR``
(default: ``.tdm-dev/`` in the repository root, git-ignored).

When an HTTPS proxy is configured through the usual environment variables
(HTTPS_PROXY / SSL_CERT_FILE), the runner makes aiohttp honour them, so it
also works behind corporate or sandbox proxies. The APK never sets these.
"""
from __future__ import annotations

import argparse
import asyncio
import logging
import os
import sys
import time
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(REPO_ROOT))
os.environ.setdefault("TDM_DATA_DIR", str(REPO_ROOT / ".tdm-dev"))


def _honour_env_proxy() -> None:
    """Make aiohttp use HTTPS_PROXY and SSL_CERT_FILE when they are set (desktop only)."""
    if not (os.environ.get("HTTPS_PROXY") or os.environ.get("https_proxy")):
        return
    import aiohttp

    original_init = aiohttp.ClientSession.__init__

    def patched_init(self, *args, **kwargs):
        kwargs.setdefault("trust_env", True)
        original_init(self, *args, **kwargs)

    aiohttp.ClientSession.__init__ = patched_init  # type: ignore[method-assign]

    ca_file = os.environ.get("SSL_CERT_FILE")
    if ca_file and Path(ca_file).exists():
        import certifi
        certifi.where = lambda: ca_file  # type: ignore[assignment]


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--minutes", type=float, default=10.0, help="how long to mine (default: 10)")
    parser.add_argument("--login-only", action="store_true", help="only log in, then exit")
    parser.add_argument("--logout", action="store_true", help="forget the saved OAuth token and exit")
    parser.add_argument("--debug", action="store_true", help="verbose logging (GQL payloads, websocket)")
    args = parser.parse_args()

    logging.basicConfig(
        level=logging.DEBUG if args.debug else logging.INFO,
        format="%(asctime)s [%(name)s] %(levelname)s - %(message)s",
        stream=sys.stdout,
    )
    _honour_env_proxy()

    from core.settings import Settings
    from core.twitch_client import TwitchClient

    settings = Settings()
    if args.logout:
        settings.oauth_token = ""
        settings.save()
        print("Saved token removed.")
        return 0

    def show(prefix):
        return lambda *a: print(f"[{prefix}]", *a, flush=True)

    login_done = asyncio.Event()
    callbacks = {
        "on_login_code": lambda code, uri: print(
            f"\n===== LOGIN CODE: {code}  →  {uri} =====\n", flush=True
        ),
        "on_login_success": lambda: login_done.set(),
        "on_print": show("print"),
        "on_status": show("status"),
        "on_progress": show("progress"),
        "on_channel": show("channel"),
        "on_drop": lambda drop: print("[drop]", drop and f"{drop.name}: {drop.current_minutes}/{drop.required_minutes}", flush=True),
        "on_inventory": lambda inv: print(f"[inventory] {len(inv)} campaigns", flush=True),
        "on_channels": lambda chs: print(f"[channels] {len(chs)} channels", flush=True),
        "on_notify": show("notify"),
    }

    async def run() -> int:
        client = TwitchClient(settings, callbacks)
        if settings.oauth_token:
            try:
                await client.login()
            except Exception as exc:
                print(f"Saved token rejected ({exc}); starting device login.")
                settings.oauth_token = ""
        if not settings.oauth_token:
            login_task = asyncio.create_task(client.start_device_login())
            done_wait = asyncio.create_task(login_done.wait())
            await asyncio.wait({login_task, done_wait}, return_when=asyncio.FIRST_COMPLETED)
            if login_task.done() and login_task.exception():
                raise login_task.exception()
        print(f"Logged in as {settings.username} (user_id={settings.user_id})", flush=True)
        if args.login_only:
            await client.close_session()
            return 0
        miner = asyncio.create_task(client.start())
        deadline = time.monotonic() + args.minutes * 60
        while time.monotonic() < deadline and not miner.done():
            await asyncio.sleep(1)
        if miner.done() and miner.exception():
            raise miner.exception()
        await client.stop()
        with_timeout = asyncio.wait_for(miner, timeout=10)
        try:
            await with_timeout
        except (asyncio.TimeoutError, asyncio.CancelledError):
            pass
        return 0

    return asyncio.run(run())


if __name__ == "__main__":
    sys.exit(main())
