# Open English WordNet

- Project: https://github.com/globalwordnet/english-wordnet, tag `2026-edition`, commit `31eff7383c1e4e23e795047ee6ffa5299cc21155`
- Release file, size and SHA-256: [`sources.json`](sources.json). The 9.4 MB archive is not vendored; the generator downloads it and refuses any other bytes.
- License: Creative Commons Attribution 4.0, on top of the Princeton WordNet license. `LICENSE.md` and `WNDB_License.txt` are unchanged copies from that tag.
- Changes made for Droidcast: `scripts/generate-dictionary.py` keeps spellings, irregular forms, part of speech, sense order, definitions, examples and synset members, and packs them into `app/src/main/assets/dictionary.dict`. Pronunciations, other relations and identifiers are dropped.

Rebuild with `python3 scripts/generate-dictionary.py`. The generated asset is 6,041,838 bytes, SHA-256 `a8be44780219f5d50387b1335e8628ab66bf105fc54372d9418aa21fbfb8777f` with Python 3.14 and its zlib. Another zlib may compress differently and give a different hash for the same contents.
