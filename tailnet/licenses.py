"""
Writes LICENSES.txt: the licences of Go and of every module that ends up in Hearth's Android library.
Run it here after changing go.mod or tags.txt. Python 3 standard library only.

    python licenses.py [path to go]
"""

import json
import os
import re
import subprocess
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
GO = sys.argv[1] if len(sys.argv) > 1 else os.environ.get("HEARTH_GO", "go")
LICENSE = re.compile(r"(licen[sc]e|copying|notice|patents)([.-].*)?$", re.IGNORECASE)
RULE = "=" * 80


def go(*args, **env):
    return subprocess.run([GO, *args], cwd=HERE, env={**os.environ, **env}, check=True, capture_output=True).stdout.decode()


def packages(arch):
    """What the library is built from for [arch], the way app/build.gradle.kts builds it."""
    tags = ",".join((HERE / "tags.txt").read_text().split())
    out = go("list", "-deps", "-json=ImportPath,Dir,Module", "-tags", tags, ".", GOOS="android", GOARCH=arch, GOARM="7", CGO_ENABLED="1")
    decoder, at = json.JSONDecoder(), 0
    while at < len(out.rstrip()):
        package, at = decoder.raw_decode(out, at)
        at += len(out[at:]) - len(out[at:].lstrip())
        yield package


def texts(folder):
    return [(f.name, f.read_text("utf-8").replace("\r\n", "\n").strip("\n")) for f in sorted(folder.iterdir()) if f.is_file() and LICENSE.match(f.name)]


def main():
    found = {}  # a licence's text to the modules under it
    missing = set()

    def add(name, folder):
        here = texts(folder)
        for _, text in here:
            names = found.setdefault(text, [])
            if name not in names:
                names.append(name)
        return bool(here)

    add(f"Go {go('env', 'GOVERSION').strip().removeprefix('go')}, its runtime and standard library", Path(go("env", "GOROOT").strip()))
    modules = {}
    for arch in ("arm64", "arm", "amd64"):
        for package in packages(arch):
            module = package.get("Module")
            if module and not module.get("Main"):
                module = module.get("Replace") or module
                modules.setdefault((module["Path"], module["Version"], module["Dir"]), set()).add(package["Dir"])
    for (path, version, root), folders in sorted(modules.items()):
        if not add(f"{path} {version}", Path(root)):
            missing.add(path)
        # Code a module took from somewhere else, with a licence of its own next to it.
        inside = {d for f in folders for d in [Path(f), *Path(f).parents] if Path(root) in d.parents}
        for folder in sorted(inside):
            add(f"{path} {version}, in {folder.relative_to(root).as_posix()}", folder)
    if missing:
        sys.exit("No licence found for: " + ", ".join(sorted(missing)))

    parts = [
        "Hearth's Tailscale library (libtailnet.so) is built from Go and the modules below. These are their licences.\n"
        "Made by licenses.py; don't edit it by hand.\n"
    ]
    for text, names in found.items():
        parts.append("\n".join([RULE, *names, RULE, "", text, ""]))
    (HERE / "LICENSES.txt").write_text("\n".join(parts), "utf-8", newline="\n")
    print(f"{len(modules)} modules, {len(found)} texts")


main()
