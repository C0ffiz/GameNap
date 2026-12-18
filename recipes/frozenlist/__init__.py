"""
Local python-for-android recipe (buildozer.spec: p4a.local_recipes).

frozenlist with its Cython extension (no Android wheels on PyPI).
"""
from pythonforandroid.recipe import PyProjectRecipe


class FrozenlistRecipe(PyProjectRecipe):
    version = "1.8.0"
    url = "https://files.pythonhosted.org/packages/source/f/frozenlist/frozenlist-{version}.tar.gz"
    name = "frozenlist"
    # link C extensions against the target libpython, not the build host's
    call_hostpython_via_targetpython = False

    def check_prebuilt(self, arch, msg=""):
        # PyPI has no Android wheels for it, only pure-Python (py3-none-any) ones, which
        # p4a's prebuilt lookup would happily pick: always compile the C extensions.
        return False

    def get_recipe_env(self, arch, **kwargs):
        env = super().get_recipe_env(arch, **kwargs)
        # target CPython headers first: the build host's pyconfig.h is x86_64 and
        # would be wrong for arm (pointer sizes differ on armeabi-v7a)
        include = " -I" + self.ctx.python_recipe.include_root(arch.arch)
        env["CFLAGS"] += include
        env["CPPFLAGS"] = env.get("CPPFLAGS", "") + include
        env["LDSHARED"] = env["CC"] + " -shared"
        return env


recipe = FrozenlistRecipe()
