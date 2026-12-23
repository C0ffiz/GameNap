"""
Local python-for-android recipe (buildozer.spec: p4a.local_recipes).

charset_normalizer (pulled in by requests, a Kivy dependency). Uses the official Android
wheel from PyPI where one exists (arm64-v8a), otherwise builds the pure-Python wheel
from source, instead of p4a installing the build host's x86_64 mypyc wheel.
"""
from pythonforandroid.recipe import PyProjectRecipe


class CharsetNormalizerRecipe(PyProjectRecipe):
    version = "3.5.3"
    url = "https://files.pythonhosted.org/packages/source/c/charset_normalizer/charset_normalizer-{version}.tar.gz"
    name = "charset_normalizer"


recipe = CharsetNormalizerRecipe()
