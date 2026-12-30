"""Compare the untouched plugin restore with an empty-home compile on this agent."""

import re
import shutil
import subprocess
import time
from collections import Counter
from pathlib import Path

home = Path(".gradle-home")
modules = home / "caches/modules-2/files-2.1"
restored = Path("restored")
fresh = Path(".")


def inventory(root):
    versions = Counter()
    sizes = Counter()
    for path in (root / home).rglob("*"):
        if not path.is_file():
            continue
        size = path.stat().st_size
        relative = path.relative_to(root)
        parts = relative.parts
        category = "/".join(parts[1:3] if parts[1] == "caches" else parts[1:2])
        if relative.parts[:len(modules.parts)] == modules.parts:
            versions[relative.relative_to(modules).parts[:3]] += size
        if len(parts) > 3 and parts[3] == "transforms":
            category += "/transforms"
        sizes[category] += size
    print(root, "bytes", sum(sizes.values()), sizes.most_common(15))
    print(root, "module versions", len(versions), "bytes", sum(versions.values()))
    return versions


def numeric(version):
    return tuple(map(int, re.findall(r"\d+", version.split("-")[0])))


print("+++ Gradle home inventory")
before = inventory(restored)
current = inventory(fresh)
older = []
for key in before.keys() - current.keys():
    replacements = [v for g, a, v in current if (g, a) == key[:2]]
    if replacements and numeric(key[2]) and numeric(key[2]) < min(map(numeric, replacements)):
        older.append(key)

for label, keys in [
    ("fresh-only", current.keys() - before.keys()),
    ("restored-only", before.keys() - current.keys()),
    ("older than all fresh versions of same module", older),
]:
    sizes = current if label == "fresh-only" else before
    print(label, len(keys), "bytes", sum(sizes[k] for k in keys))
for g, a, v in sorted(older, key=before.get, reverse=True)[:15]:
    print(g, a, v, "->", sorted(z for x, y, z in current if (x, y) == (g, a)), before[g, a, v])

print("+++ Matched tgz replay")
for label, root in [("full", restored), ("minus-older", restored), ("fresh", fresh)]:
    archive = Path(label + ".tgz").absolute()
    exclusions = []
    if label == "minus-older":
        exclusions = ["--exclude=" + str(modules.joinpath(*k)) for k in older]
    subprocess.run(
        ["tar", "czf", archive, "--anchored", "--no-wildcards", *exclusions, home],
        cwd=root,
        check=True,
    )
    print(label, "compressed bytes", archive.stat().st_size)

target = Path("replay")
target.mkdir()
for label in ["full", "minus-older", "fresh", "fresh", "minus-older", "full", "minus-older", "full", "fresh"]:
    start = time.monotonic()
    subprocess.run(["tar", "xzf", label + ".tgz", "-C", target, home], check=True)
    print(label, "extract seconds", round(time.monotonic() - start, 3))
    if label == "minus-older":
        assert not any((target / modules.joinpath(*k)).exists() for k in older)
    shutil.rmtree(target / home)
