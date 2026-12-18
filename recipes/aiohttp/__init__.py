"""
Local python-for-android recipe for aiohttp (buildozer.spec: p4a.local_recipes).

p4a's own aiohttp recipe is pinned to aiohttp 3.8.3 (2022), whose pre-generated
C extensions don't compile against Python 3.14 (removed CPython internals such
as PyLongObject.ob_digit). This builds a current aiohttp in pure-Python mode
(AIOHTTP_NO_EXTENSIONS=1): no cross-compiled C code, same API, ample speed for
the handful of requests per minute the miner makes. Its dependencies (multidict,
yarl, frozenlist, propcache, aiosignal, aiohappyeyeballs, attrs) are listed in
buildozer.spec and fall back to their pure-Python implementations as well.
"""
from pythonforandroid.recipe import PyProjectRecipe


class AiohttpPurePythonRecipe(PyProjectRecipe):
    version = "3.13.5"
    url = "https://files.pythonhosted.org/packages/source/a/aiohttp/aiohttp-{version}.tar.gz"
    name = "aiohttp"

    def get_recipe_env(self, arch, **kwargs):
        env = super().get_recipe_env(arch, **kwargs)
        env["AIOHTTP_NO_EXTENSIONS"] = "1"
        return env


recipe = AiohttpPurePythonRecipe()
