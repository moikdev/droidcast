#!/usr/bin/env python3
"""Build the offline dictionary asset from an Open English WordNet JSON release.

    python3 scripts/generate-dictionary.py [english-wordnet-2026-json.zip]

Without a path the release named in third_party/open-english-wordnet/sources.json
is downloaded. Either way its SHA-256 must match before anything is written.

Asset layout, integers big-endian, `str` = varint length + UTF-8 (see DictionaryFile.kt):
    header     "DCDICT01", u32 file length, u32 directory length, u32 directory CRC-32
    directory  u32 count, then per word block   u32 offset, size, raw size, CRC-32, str first key
               u32 count, then per synset block u32 offset, size, raw size, CRC-32, u32 first ordinal
    blocks     raw deflate; the CRC-32 covers the stored bytes
    word       str key, u8 weight, varint size, then
               varint headwords: str spelling ("" = key), varint parts: u8 part, varint senses: varint synset
               varint base forms: str key, u8 part
    synset     varint size, str definition, varint examples: str, varint members: str
A part is 0 noun, 1 verb, 2 adjective, 3 adverb. A verb adds 128 if its past tense is irregular (see, not
"seed") and 64 if it doubles its last letter (hat gives "hatted", so "hated" belongs to hate).
"""
import collections
import hashlib
import json
import re
import struct
import sys
import unicodedata
import urllib.request
import zipfile
import zlib
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SOURCE = ROOT / 'third_party/open-english-wordnet'
ASSETS = ROOT / 'app/src/main/assets'
MAGIC = b'DCDICT01'
BLOCK = 32 * 1024
PARTS = {'n': 0, 'v': 1, 'a': 2, 'r': 3}
IRREGULAR, DOUBLES = 0x80, 0x40
# These are headwords for another meaning ("faster", someone who fasts), so the app would not
# try them as comparatives. Listed by hand: a rule would also claim "number" and "matter".
COMPARATIVES = """cleaner closer closest commoner cooler damper dearest faster fastest fresher fuller graver leaner
    lighter longer longest nearer nearest prompter quicker quickest ranker rasher sharper slicker slower slowest smoother
    sounder steeper stranger warmer""".split()
# Listed upstream, but not what anyone looking up "offer" or "feed" means.
IGNORED_FORMS = {('offer', 'off'), ('feed', 'fee')}
# Rules would find these regular past tenses, which are no more likely to be meant.
NO_REGULAR_PAST = {'fee', 'wee'}


def fold(text):
    """The search key. DictionaryFile.fold must agree."""
    text = unicodedata.normalize('NFKD', text.lower().replace('’', "'"))
    kinds = [(c, unicodedata.category(c)) for c in text]
    return ' '.join(''.join(' ' if kind == 'Pd' or c == '_' else c for c, kind in kinds if kind not in ('Mn', 'Cf')).split())


def varint(value):
    out = bytearray()
    while value > 127:
        out.append(value & 127 | 128)
        value >>= 7
    out.append(value)
    return bytes(out)


def string(text):
    data = text.encode()
    return varint(len(data)) + data


def sequence(items):
    return varint(len(items)) + b''.join(items)


def sized(data):
    return varint(len(data)) + data


def load(path):
    manifest = json.loads((SOURCE / 'sources.json').read_text())
    if path is None:
        path = ROOT / 'build' / manifest['url'].rsplit('/', 1)[1]
        if not path.exists():
            path.parent.mkdir(exist_ok=True)
            with urllib.request.urlopen(manifest['url'], timeout=60) as response:
                path.write_bytes(response.read(manifest['bytes'] + 1))
    if hashlib.sha256(path.read_bytes()).hexdigest() != manifest['sha256']:
        raise SystemExit(f'Checksum mismatch: {path}')
    entries, synsets = {}, {}
    with zipfile.ZipFile(path) as archive:
        for name in sorted(archive.namelist()):
            if name.endswith('.json') and not name.endswith('/frames.json'):
                (entries if '/entries-' in name else synsets).update(json.loads(archive.read(name)))
    return entries, synsets


def example(value):
    return value if isinstance(value, str) else f"{value['text']} — {value['source']}"


def words(entries, ordinals):
    """Yield (key, record) for every headword and every irregular inflection."""
    headwords = collections.defaultdict(list)
    bases = collections.defaultdict(set)
    weights = collections.Counter()
    for spelling, entry in entries.items():
        key = fold(spelling)
        senses, flags = collections.defaultdict(list), IRREGULAR if spelling in NO_REGULAR_PAST else 0
        for homograph, part in entry.items():
            code = PARTS[homograph[0]]  # "n-1" and "n-2" are nouns pronounced differently
            senses[code] += [ordinals[sense['synset']] for sense in part['sense']]
            for form in part.get('form', []):
                if fold(form) != key and (form, spelling) not in IGNORED_FORMS:
                    bases[fold(form)].add((key, code))
                if code == PARTS['v']:
                    flags |= DOUBLES if form.startswith(spelling + spelling[-1]) else 0 if form.endswith(('ed', 'ing')) else IRREGULAR
        total = sum(map(len, senses.values()))
        weights[key] += total
        # The part of speech with most senses is usually the one people mean.
        parts = [bytes([code | (flags if code == PARTS['v'] else 0)]) + sequence([varint(n) for n in found])
                 for code, found in sorted(senses.items(), key=lambda item: (-len(item[1]), item[0]))]
        headwords[key].append(((spelling != spelling.lower(), -total, spelling),
                               string('' if spelling == key else spelling) + sequence(parts)))
    for form in COMPARATIVES:
        stem = form.removesuffix('est').removesuffix('er')
        bases[form].add((next(base for base in (stem, stem + 'e') if 'a' in entries.get(base, {})), PARTS['a']))
    for form, targets in bases.items():
        if form not in headwords:
            weights[form] = max(weights[key] for key, _ in targets)
    for key in sorted(headwords.keys() | bases.keys(), key=str.encode):
        body = sequence([record for _, record in sorted(headwords.get(key, []))])
        body += sequence([string(base) + bytes([code]) for base, code in sorted(bases.get(key, []))])
        yield key, string(key) + bytes([min(weights[key], 255)]) + sized(body)


def pack(records):
    """Group (label, record) pairs into (first label, raw size, deflated bytes) blocks."""
    blocks, first, raw = [], None, b''
    for label, record in records:
        if raw and len(raw) + len(record) > BLOCK:
            blocks.append((first, raw))
            raw = b''
        if not raw:
            first = label
        raw += record
    blocks.append((first, raw))
    packed = []
    for first, raw in blocks:
        deflate = zlib.compressobj(9, zlib.DEFLATED, -15, 9)
        packed.append((first, len(raw), deflate.compress(raw) + deflate.flush()))
    return packed


def main():
    entries, synsets = load(Path(sys.argv[1]) if len(sys.argv) > 1 else None)
    ordinals = {name: index for index, name in enumerate(synsets)}
    synset_records = [(index, sized(string('; '.join(s['definition'])) + sequence([string(example(e)) for e in s.get('example', [])]) +
                                    sequence([string(m) for m in s['members']]))) for index, s in enumerate(synsets.values())]
    word_records = list(words(entries, ordinals))
    tables = [(pack(word_records), string), (pack(synset_records), lambda n: struct.pack('>I', n))]
    size = sum(4 + sum(16 + len(encode(first)) for first, _, _ in blocks) for blocks, encode in tables)
    offset = len(MAGIC) + 12 + size
    directory, body = b'', b''
    for blocks, encode in tables:
        directory += struct.pack('>I', len(blocks))
        for first, raw, data in blocks:
            directory += struct.pack('>IIII', offset + len(body), len(data), raw, zlib.crc32(data)) + encode(first)
            body += data
    assert len(directory) == size
    output = MAGIC + struct.pack('>III', offset + len(body), size, zlib.crc32(directory)) + directory + body
    (ASSETS / 'dictionary.dict').write_bytes(output)
    (ASSETS / 'OEWN-LICENSE').write_text((SOURCE / 'LICENSE.md').read_text() + '\n\n' + (SOURCE / 'WNDB_License.txt').read_text())
    print(f'{len(entries)} headwords, {len(word_records)} keys, {len(synsets)} synsets, '
          f'{len(output)} bytes, sha256 {hashlib.sha256(output).hexdigest()}')


if __name__ == '__main__':
    main()
