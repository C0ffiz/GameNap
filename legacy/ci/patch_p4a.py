"""
ci/patch_p4a.py
===============
Patch a python-for-android checkout before building (used by CI and
tools/setup_android_build.sh).

1. Recipe download URLs are pointed at hosts that serve the files directly
over HTTPS:
  - download.savannah.gnu.org answers with redirects to random third-party
    mirrors; p4a develop already switched freetype to download-mirror.savannah.gnu.org.
  - harfbuzz is fetched over plain http://, which HTTPS-only proxies refuse.

2. The build venv is no longer pip-self-upgraded (backport of p4a d2ee8c54).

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


def patch_build_venv() -> None:
    """
    Backport of p4a develop d2ee8c54 "build: avoid pip self-upgrade corrupting the
    build venv": `pip install -U pip` inside the reused build venv can leave pip
    half-upgraded (ImportError: cannot import name 'capture_logging'), breaking
    every later build. Recreate the venv cleanly and keep its bundled pip.
    """
    build_py = P4A_ROOT / "pythonforandroid" / "build.py"
    txt = build_py.read_text()
    patched = txt.replace(
        "shprint(host_python, '-m', 'venv', 'venv')",
        "shprint(host_python, '-m', 'venv', '--clear', 'venv')",
    )
    patched = patched.replace(
        """        info('Upgrade pip to latest version')
        shprint(sh.bash, '-c', (
            "source venv/bin/activate && pip install -U pip"
        ), _env=copy.copy(base_env))
""",
        "",
    )
    if patched != txt:
        build_py.write_text(patched)
        print(f"[patch] build venv pip self-upgrade removed: {build_py}")


if __name__ == "__main__":
    patch_download_urls()
    patch_build_venv()
    print("[patch] Done.")
