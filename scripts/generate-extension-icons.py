#!/usr/bin/env python3
"""Map Raycast's built-in icon names to Material Symbols and write the bundled path table.

Raycast's own artwork is proprietary and is never used. Every glyph comes from
google/material-design-icons (Apache-2.0) at the pinned commit below.
Usage: python3 scripts/generate-extension-icons.py
"""
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from urllib.request import urlopen
import re

COMMIT = "10ecc14790612ca8fd164e3f4ffe9c16fc50d5b7"
BASE = f"https://raw.githubusercontent.com/google/material-design-icons/{COMMIT}/symbols/web"
ROOT = Path(__file__).resolve().parent.parent
ENUMS = ROOT / "third_party/tinycast-runtime/src/api/enums.generated.js"
MAPPING = ROOT / "third_party/material-symbols/raycast-icon-map.tsv"
OUTPUT = ROOT / "app/src/main/assets/extension-icons.tsv"
SVG = re.compile(r'<svg xmlns="http://www\.w3\.org/2000/svg" height="24" viewBox="0 -960 960 960" '
                 r'width="24"><path d="([^"]+)"/></svg>')


def fetch(symbol):
    name, _, fill = symbol.partition(":")
    url = f"{BASE}/{name}/materialsymbolsrounded/{name}{'_fill1' if fill else ''}_24px.svg"
    with urlopen(url, timeout=30) as response:
        text = response.read(65536).decode()
    match = SVG.fullmatch(text.strip())
    if not match:
        raise SystemExit(f"Unexpected SVG shape for {symbol}")
    return symbol, match[1]


def main():
    block = re.search(r"export const Icon = Object\.freeze\(\{(.*?)\}\)", ENUMS.read_text(), re.S)[1]
    # Number00…Number99 are drawn as text in a rounded square, so they need no artwork.
    names = {n for n in re.findall(r'"([a-z0-9-]+-16)"', block) if not re.fullmatch(r"number-\d\d-16", n)}
    mapping = dict(line.split("\t") for line in MAPPING.read_text().splitlines() if line and not line.startswith("#"))
    if names != set(mapping):
        raise SystemExit(f"Unmapped: {sorted(names - set(mapping))}\nUnknown: {sorted(set(mapping) - names)}")
    with ThreadPoolExecutor(8) as pool:
        paths = dict(pool.map(fetch, sorted(set(mapping.values()))))
    OUTPUT.write_text("".join(f"{name}\t{paths[mapping[name]]}\n" for name in sorted(mapping)))
    print(f"{len(mapping)} names, {len(paths)} symbols, {OUTPUT.stat().st_size} bytes")


if __name__ == "__main__":
    main()
