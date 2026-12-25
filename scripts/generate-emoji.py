#!/usr/bin/env python3
"""Build the offline picker from the vendored gemoji and Unicode sources."""
import hashlib
import json
import re
import unicodedata
import zipfile
import xml.etree.ElementTree as ET
from pathlib import Path

root = Path(__file__).resolve().parent.parent
source = json.loads((root / 'third_party/gemoji/emoji.json').read_text())
rows = []
for entry in source:
    glyph = entry['emoji']
    rows.append((glyph, entry['description'], entry['category'], ' '.join(entry['aliases'] + entry['tags'])))
# Small, explicit symbol collection authored for Droidcast. Unicode glyphs only;
# Android supplies the font artwork. This is not the complete Unicode repertoire.
symbols = [
    ('→', 'right arrow', 'right next forward'), ('←', 'left arrow', 'left back previous'),
    ('↑', 'up arrow', 'up north'), ('↓', 'down arrow', 'down south'),
    ('↔', 'left right arrow', 'horizontal both'), ('⇒', 'right double arrow', 'implies implication'),
    ('⇐', 'left double arrow', 'implied'), ('⇔', 'equivalence', 'if and only if iff'),
    ('↵', 'return', 'enter keyboard'), ('⌘', 'command key', 'mac keyboard cmd'),
    ('⌥', 'option key', 'alt keyboard'), ('⌃', 'control key', 'ctrl keyboard'),
    ('⇧', 'shift key', 'keyboard'), ('⎋', 'escape key', 'esc keyboard'),
    ('⌫', 'backspace key', 'delete keyboard'), ('⇥', 'tab key', 'keyboard'),
    ('±', 'plus minus', 'math positive negative'), ('×', 'multiplication', 'math times multiply'),
    ('÷', 'division', 'math divide'), ('≠', 'not equal', 'math unequal'),
    ('≈', 'approximately equal', 'math almost'), ('≤', 'less than or equal', 'math'),
    ('≥', 'greater than or equal', 'math'), ('∞', 'infinity', 'math infinite'),
    ('√', 'square root', 'math radical'), ('∑', 'summation', 'math sigma sum'),
    ('∏', 'product', 'math pi'), ('∫', 'integral', 'math calculus'),
    ('∂', 'partial derivative', 'math calculus'), ('∆', 'increment', 'math delta change'),
    ('∈', 'element of', 'math set membership'), ('∉', 'not element of', 'math set'),
    ('∅', 'empty set', 'math null'), ('∩', 'intersection', 'math set'),
    ('∪', 'union', 'math set'), ('∀', 'for all', 'math universal'),
    ('∃', 'there exists', 'math existential'), ('π', 'pi', 'greek math circle'),
    ('α', 'alpha', 'greek'), ('β', 'beta', 'greek'), ('γ', 'gamma', 'greek'),
    ('δ', 'delta', 'greek'), ('ε', 'epsilon', 'greek'), ('θ', 'theta', 'greek'),
    ('λ', 'lambda', 'greek'), ('μ', 'mu', 'greek micro'), ('σ', 'sigma', 'greek'),
    ('φ', 'phi', 'greek'), ('ω', 'omega', 'greek'), ('Ω', 'capital omega', 'greek ohm resistance'),
    ('€', 'euro', 'currency money'), ('£', 'pound sterling', 'currency money gbp'),
    ('¥', 'yen', 'currency money jpy yuan'), ('₹', 'indian rupee', 'currency money inr'),
    ('₩', 'won', 'currency money krw'), ('₿', 'bitcoin', 'currency money btc'),
    ('°', 'degree', 'temperature angle'), ('℃', 'degrees celsius', 'temperature'),
    ('℉', 'degrees fahrenheit', 'temperature'), ('²', 'superscript two', 'squared power'),
    ('³', 'superscript three', 'cubed power'), ('½', 'one half', 'fraction'),
    ('¼', 'one quarter', 'fraction'), ('¾', 'three quarters', 'fraction'),
    ('•', 'bullet', 'list dot'), ('…', 'ellipsis', 'dots punctuation'),
    ('–', 'en dash', 'punctuation range'), ('—', 'em dash', 'punctuation'),
    ('§', 'section sign', 'paragraph legal'), ('†', 'dagger', 'footnote'),
]
rows.extend((glyph, name, 'Text symbols', keywords) for glyph, name, keywords in symbols)
# Append new entries so the relative order of existing favorites and shortcuts is stable.
unicode_root = root / 'third_party/unicode-emoji'
manifest = json.loads((unicode_root / 'sources.json').read_text(encoding='utf-8'))
with zipfile.ZipFile(unicode_root / 'sources.zip') as archive:
    if len(archive.namelist()) != len(manifest) or set(archive.namelist()) != set(manifest):
        raise ValueError('Unexpected Unicode source inventory')
    sources = {name: archive.read(name) for name in manifest}
for name, data in sources.items():
    if hashlib.sha256(data).hexdigest() != manifest[name]['sha256']:
        raise ValueError(f'Unicode source checksum mismatch: {name}')

assets = root / 'app/src/main/assets'
(assets / 'UNICODE-LICENSE').write_bytes(sources['LICENSE'])
category = subgroup = None
qualified = set()
unicode_names = {}
for line in sources['emoji-test.txt'].decode('utf-8').splitlines():
    if line.startswith('# group: '):
        category = line.removeprefix('# group: ')
        subgroup = None
    if line.startswith('# subgroup: '):
        subgroup = line.removeprefix('# subgroup: ').replace('-', ' ')
    if not line or line.startswith('#'):
        continue
    values, description = line.split('#', 1)
    points, status = map(str.strip, values.split(';'))
    if status not in ('fully-qualified', 'component'):
        continue
    glyph = ''.join(chr(int(point, 16)) for point in points.split())
    match = re.fullmatch(r'(\S+) E[\d.]+ (.+)', description.strip())
    if match is None or match[1] != glyph or glyph in qualified or not category or not subgroup:
        raise ValueError(f'Invalid emoji data: {line}')
    qualified.add(glyph)
    if status == "fully-qualified":
        unicode_names[match[2]] = glyph
    rows.append((glyph, match[2], category, subgroup))

entries = {}
for glyph, name, category, keywords in rows:
    if glyph not in entries:
        identity = '-'.join(f'{ord(c):x}' for c in glyph)
        entries[glyph] = (identity, glyph, name, category, keywords)

def tsv(fields):
    if any(any(c in value for c in '\t\n\r') for value in fields):
        raise ValueError(f'Invalid TSV field: {fields!r}')
    return '\t'.join(fields)

header = '# Generated by scripts/generate-emoji.py; see third_party/{gemoji,unicode-emoji}/UPSTREAM.md'
(assets / 'emoji-catalog.tsv').write_text('\n'.join([header, *map(tsv, entries.values())]) + '\n', encoding='utf-8')
# Unicode sometimes uses entirely different code points for mixed and uniform tones.
# Group the qualified records by their English Unicode descriptors, retaining the
# original sequence in every slot. Never derive a glyph by inserting modifiers.
tones = ['light skin tone', 'medium-light skin tone', 'medium skin tone', 'medium-dark skin tone', 'dark skin tone']
families = {}
for name, glyph in unicode_names.items():
    if not any(0x1F3FB <= ord(c) <= 0x1F3FF for c in glyph):
        continue
    base, _, descriptors = name.partition(': ')
    parts = descriptors.split(', ')
    labels = tuple(tones.index(part) for part in parts if part in tones)
    if len(labels) not in (1, 2):
        raise ValueError(f'Unrecognized tone description: {name}')
    other = [part for part in parts if part not in tones]
    # Generic mixed couples are named "person, person"; the default and
    # uniform-tone records for these two families omit that descriptor.
    if other == ['person', 'person'] and base in ('kiss', 'couple with heart'):
        other = []
    family = unicode_names[base + (': ' + ', '.join(other) if other else '')]
    slots = families.setdefault(family, {})
    if labels in slots:
        raise ValueError(f'Duplicate tone variant: {name}')
    slots[labels] = glyph

tone_rows = []
for family, slots in families.items():
    if any(len(key) == 2 for key in slots):
        ordered = [slots.get((a, b), slots.get((a,)) if a == b else None) for a in range(5) for b in range(5)]
    else:
        ordered = [slots.get((i,)) for i in range(5)]
    if None in ordered or len(ordered) != len(slots) or set(ordered) != set(slots.values()):
        raise ValueError(f'Incomplete tone family: {family}')
    tone_rows.append(tsv([entries[g][0] for g in [family, *ordered]]))
(assets / 'emoji-tone-families.tsv').write_text('\n'.join(tone_rows) + '\n', encoding='utf-8')
packs = assets / 'emoji-keywords'
packs.mkdir(exist_ok=True)
for locale in sorted(Path(name).stem for name in sources if name.startswith('annotations/')):
    annotations = {}
    for directory in ('annotationsDerived', 'annotations'):
        xml = ET.fromstring(sources[f'{directory}/{locale}.xml'])
        for item in xml.findall('./annotations/annotation'):
            if 'alt' in item.attrib:
                continue
            terms = [word.strip() for word in (item.text or '').split('|')]
            terms = [word for word in terms if word and word not in ('↑↑↑', '∅∅∅')]
            if terms:
                annotations.setdefault(item.attrib['cp'], {})[item.get('type', 'keywords')] = terms
    lines = []
    for glyph, (identity, *_) in entries.items():
        entry = annotations.get(glyph.replace('\ufe0f', ''), {})
        if entry:
            title = next(iter(entry.get('tts', [])), '')
            terms = [term for term in dict.fromkeys(entry.get('keywords', [])) if term != title]
            # Normalize searchable terms once on the build host. Preserve glyphs and IDs verbatim.
            # The title is also shown, so it keeps its spelling and EmojiCatalog normalizes it.
            folded = [unicodedata.normalize('NFC', word).lower().replace('_', ' ').replace('-', ' ').strip() for word in terms]
            lines.append(tsv([identity, unicodedata.normalize('NFC', title).strip(), *folded]))
    (packs / f'{locale}.tsv').write_text('\n'.join(lines) + '\n', encoding='utf-8')
print(f'{len(entries)} picker entries, {len(qualified)} Unicode sequences')
