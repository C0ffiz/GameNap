"""
Twitch login through the website (OAuth implicit grant), as upstream
DevilXD/TwitchDropsMiner does since Oct 2026.

Why not the device code flow anymore: Twitch's /oauth2/device endpoint now
answers the ANDROID_APP client ID with "invalid client", and the clients that
still accept device codes can't mine: SMARTBOX tokens get `dropCampaigns: null`
from the ViewerDropsDashboard query, and WEB-family clients fail Twitch's
integrity check. ANDROID_APP tokens obtained through the website work.

Flow: open login_url() in a browser (an in-app WebView on Android, see
ui/webview_login.py), the user logs in on Twitch's own page, Twitch redirects
to https://www.twitch.tv/#access_token=<token> (forwarded to m.twitch.tv for
mobile browsers); extract_token() reads it.
The app never sees the password.
"""
from __future__ import annotations

import re
from urllib.parse import quote, urlsplit

from core.constants import ClientType

# The ANDROID_APP client uses "https://www.twitch.tv/" (with the trailing slash) as its
# redirect URL. Other clients would need their own redirect URL (see upstream).
REDIRECT_URI = "https://www.twitch.tv/"
_TOKEN_RE = re.compile(r"#(?:.*&)?access_token=(\w+)", re.I)


def login_url(client_id: str = ClientType.ANDROID_APP.CLIENT_ID) -> str:
    """Twitch login page that ends with a redirect carrying the access token."""
    redirect_params = (
        f"client_id={client_id}&redirect_uri={quote(REDIRECT_URI, safe='')}&response_type=token"
    )
    return (
        f"https://www.twitch.tv/login?client_id={client_id}"
        f"&redirect_params={quote(redirect_params, safe='')}"
    )


def extract_token(url: str | None) -> str | None:
    """
    The access token from the post-login redirect URL, or None if it isn't there (yet).

    Accepts any https twitch.tv host: with a mobile user agent Twitch forwards
    www.twitch.tv/#access_token=... to m.twitch.tv/?desktop-redirect=true#access_token=...
    """
    if not url:
        return None
    try:
        parts = urlsplit(url)
    except ValueError:
        return None
    host = (parts.hostname or "").lower()
    if parts.scheme != "https" or not (host == "twitch.tv" or host.endswith(".twitch.tv")):
        return None
    match = _TOKEN_RE.search("#" + parts.fragment)
    return match.group(1) if match else None
