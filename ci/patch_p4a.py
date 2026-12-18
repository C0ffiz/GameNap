"""
ci/patch_p4a.py
===============
Patch a python-for-android checkout before building (used by CI and
tools/setup_android_build.sh).

Recipe download URLs are pointed at hosts that serve the files directly
over HTTPS:
  - download.savannah.gnu.org answers with redirects to random third-party
    mirrors; p4a develop already switched freetype to download-mirror.savannah.gnu.org.
  - harfbuzz is fetched over plain http://, which HTTPS-only proxies refuse.

Android 14 foreground service: no patch is needed anymore. p4a declares
android:foregroundServiceType itself for named services, configured in
buildozer.spec (services = TDMService:...:foreground:foregroundServiceType=dataSync).
The previous manifest/Java patches targeted the generic
org.kivy.android.PythonService and silently stopped matching newer p4a.

Usage:
    python3 ci/patch_p4a.py <p4a_root_dir>
"""
import pathlib
import sys

P4A_ROOT = pathlib.Path(sys.argv[1]) if len(sys.argv) > 1 else pathlib.Path(".")

URL_REPLACEMENTS = {
    "https://download.savannah.gnu.org/": "https://download-mirror.savannah.gnu.org/",
    "http://www.freedesktop.org/": "https://www.freedesktop.org/",
}


def patch_download_urls() -> None:
    recipes_dir = P4A_ROOT / "pythonforandroid" / "recipes"
    if not recipes_dir.is_dir():
        sys.exit(f"[patch] ERROR: {recipes_dir} not found, is {P4A_ROOT} a p4a checkout?")
    for recipe in recipes_dir.glob("*/__init__.py"):
        txt = recipe.read_text()
        patched = txt
        for old, new in URL_REPLACEMENTS.items():
            patched = patched.replace(old, new)
        if patched != txt:
            recipe.write_text(patched)
            print(f"[patch] download URL patched: {recipe}")


if __name__ == "__main__":
    patch_download_urls()
    print("[patch] Done.")
