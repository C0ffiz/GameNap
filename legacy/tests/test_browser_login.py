"""Offline tests for the website login helpers (core/browser_login.py)."""
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from core.browser_login import extract_token, login_url  # noqa: E402
from core.constants import CLIENT_ID, ClientType  # noqa: E402


def test_login_url_matches_upstream():
    cid = ClientType.ANDROID_APP.CLIENT_ID
    assert login_url() == (
        f"https://www.twitch.tv/login?client_id={cid}&redirect_params=client_id%3D{cid}"
        "%26redirect_uri%3Dhttps%253A%252F%252Fwww.twitch.tv%252F%26response_type%3Dtoken"
    )


def test_default_client_is_android_app():
    # SMARTBOX tokens can't see drop campaigns; WEB fails the integrity check
    assert CLIENT_ID == ClientType.ANDROID_APP.CLIENT_ID


def test_extract_token():
    assert extract_token("https://www.twitch.tv/#access_token=abc123&scope=&token_type=bearer") == "abc123"
    assert extract_token("https://www.twitch.tv/#scope=&access_token=xyz789") == "xyz789"
    assert extract_token("https://www.twitch.tv/login?client_id=x") is None
    assert extract_token("https://evil.example/#access_token=abc123") is None
    # mobile user agents are forwarded to m.twitch.tv, token still in the fragment
    assert extract_token("https://m.twitch.tv/?desktop-redirect=true#access_token=mob42&scope=") == "mob42"
    assert extract_token("https://twitch.tv/#access_token=bare1") == "bare1"
    assert extract_token("https://eviltwitch.tv/#access_token=x") is None
    assert extract_token("https://twitch.tv.evil.example/#access_token=x") is None
    assert extract_token("http://www.twitch.tv/#access_token=plain") is None
    assert extract_token("https://www.twitch.tv/?access_token=query_not_fragment") is None
    assert extract_token("") is None
    assert extract_token(None) is None
