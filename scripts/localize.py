#!/usr/bin/env python3
"""Moves English text out of Kotlin into string resources and fills in the translations.

  extract SLICE FILE.kt...   turn tr("Text $value") in the files into tr(R.string.slice_text, value)
  fill --tinycast FOLDER     copy Tinycast's translations where the English is the same
  todo [SLICE]               print a worksheet of what is still untranslated
  apply WORKSHEET            write a filled-in worksheet into the eight languages
  left                       count the text still written in each source file

LocalizationTest checks the result. The steps are explained in docs/LOCALIZATION.md.
"""
import argparse
import json
import re
import sys
import xml.etree.ElementTree as ET
from collections import OrderedDict
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
RES = ROOT / 'app/src/main/res'
SOURCE = ROOT / 'app/src/main/java/dev/tinycast/android'
# The plural forms each language needs, as in Tinycast's check-localizations.js.
LANGUAGES = OrderedDict(de=['one', 'other'], es=['one', 'many', 'other'], fr=['one', 'many', 'other'], ja=['other'],
                        ko=['other'], pt=['one', 'many', 'other'], ru=['one', 'few', 'many', 'other'], zh=['other'])
SHARED = 'strings'
PLACEHOLDER = re.compile(r'%(\d+)\$[sd]')


def folder(language):
    return RES / {'en': 'values', 'zh': 'values-b+zh+Hans'}.get(language, f'values-{language}')


def file_of(slice_name, language):
    name = SHARED if slice_name == SHARED else f'strings_{slice_name}'
    return folder(language) / f'{name}.xml'


def slices():
    return [SHARED] + sorted(p.stem[len('strings_'):] for p in folder('en').glob('strings_*.xml'))


# --- string resources -------------------------------------------------------------------------------------------

def escape(text):
    text = text.replace('\\', '\\\\').replace('\n', '\\n').replace("'", "\\'").replace('"', '\\"')
    text = text.replace('\u00a0', '\\u00a0').replace('&', '&amp;').replace('<', '&lt;').replace('>', '&gt;')
    if text[:1] in ('@', '?'):
        text = '\\' + text
    return f'"{text}"' if text != text.strip() or '  ' in text else text


def unescape(text):
    text = text or ''
    if len(text) > 1 and text[0] == text[-1] == '"' and not text.endswith('\\"'):
        text = text[1:-1]
    return re.sub(r'\\(u[0-9a-fA-F]{4}|.)', lambda m: chr(int(m[1][1:], 16)) if len(m[1]) == 5 else {'n': '\n', 't': '\t'}.get(m[1], m[1]), text)


def read(path):
    """Name to text, or to a dict of quantity to text for a plural."""
    found = OrderedDict()
    if path.exists():
        for node in ET.parse(path).getroot():
            if node.tag == 'string':
                found[node.get('name')] = unescape(node.text)
            elif node.tag == 'plurals':
                found[node.get('name')] = OrderedDict((i.get('quantity'), unescape(i.text)) for i in node)
    return found


def write(path, entries):
    path.parent.mkdir(exist_ok=True)
    lines = ['<?xml version="1.0" encoding="utf-8"?>', '<resources>']
    for name, value in entries.items():
        if isinstance(value, dict):
            lines += [f'    <plurals name="{name}">'] + [f'        <item quantity="{q}">{escape(t)}</item>' for q, t in value.items()] + ['    </plurals>']
        else:
            # Without values the text is not a format, so lint must not read "5 % aproximadamente" as one.
            plain = ' formatted="false"' if '%' in value and not PLACEHOLDER.search(value) else ''
            lines.append(f'    <string name="{name}"{plain}>{escape(value)}</string>')
    path.write_text('\n'.join(lines + ['</resources>', '']), encoding='utf-8')


def write_translations(slice_name, language, translations):
    """Keeps the order of the English file, and drops what English no longer has."""
    english = read(file_of(slice_name, 'en'))
    if language == 'de':
        translations = {name: OrderedDict((q, german(t)) for q, t in value.items()) if isinstance(value, dict) else german(value) for name, value in translations.items()}
    write(file_of(slice_name, language), OrderedDict((name, translations[name]) for name in english if name in translations))


def german(text):
    """A no-break space before the dots, so that they never start a line."""
    return text.replace(' …', '\u00a0…')


# --- extract ----------------------------------------------------------------------------------------------------

# Words that Java, and so Android, does not allow as a resource name. Only the ones that are also a word on a button.
RESERVED = {'break', 'case', 'char', 'class', 'continue', 'default', 'double', 'final', 'import', 'new', 'package', 'private',
            'protected', 'public', 'return', 'short', 'switch', 'this', 'try'}
ESCAPES = {'n': '\n', 't': '\t', 'r': '\r', 'b': '\b', '"': '"', "'": "'", '\\': '\\', '$': '$'}


def literal(source, at):
    """Reads the Kotlin string whose opening quote is at [at]. Returns its parts, str or ('expression',), and the end."""
    parts, text = [], ''
    i = at + 1
    while source[i] != '"':
        c = source[i]
        if c == '\\':
            if source[i + 1] == 'u':
                text += chr(int(source[i + 2:i + 6], 16)); i += 6
            else:
                text += ESCAPES[source[i + 1]]; i += 2
        elif c == '$' and source[i + 1] == '{':
            end = closing(source, i + 1)
            parts += [text, (source[i + 2:end].strip(),)]; text = ''; i = end + 1
        elif c == '$' and (source[i + 1].isalpha() or source[i + 1] == '_'):
            name = re.match(r'\w+', source[i + 1:])[0]
            parts += [text, (name,)]; text = ''; i += 1 + len(name)
        elif c == '\n':
            raise ValueError('a string is not closed')
        else:
            text += c; i += 1
    return [p for p in parts + [text] if p != ''], i + 1


def closing(source, at):
    """The bracket that closes the one at [at], stepping over strings and characters."""
    depth = 0
    i = at
    while i < len(source):
        c = source[i]
        if source.startswith('"""', i):
            i = source.index('"""', i + 3) + 3; continue
        if c == '"':
            i = literal(source, i)[1]; continue
        if c == "'" and (m := re.match(r"'(\\u....|\\.|[^\\'])'", source[i:])):
            i += len(m[0]); continue
        if source.startswith('//', i):
            i = source.index('\n', i); continue
        if c in '([{':
            depth += 1
        elif c in ')]}':
            depth -= 1
            if depth == 0:
                return i
        i += 1
    raise ValueError('a bracket is not closed')


def slug(parts, length=44):
    words = re.findall(r'[a-z0-9]+', ''.join(p for p in parts if isinstance(p, str)).lower().replace('’', '').replace("'", ''))
    name = ''
    for word in words:
        if name and len(name) + len(word) >= length:
            break
        name += ('_' if name else '') + word
    return f'{name}_text' if name in RESERVED else name or 'text'


def resource_text(parts, arguments):
    """The resource text. New expressions are added to [arguments]; a repeated one keeps its number."""
    if not arguments and not any(isinstance(p, tuple) for p in parts):
        return ''.join(parts)
    text = ''
    for part in parts:
        if isinstance(part, tuple):
            if part[0] not in arguments:
                arguments.append(part[0])
            text += f'%{arguments.index(part[0]) + 1}$s'
        else:
            text += part.replace('%', '%%')
    return text


class Extractor:
    """Rewrites marked text: tr("…"), R.string("…") for a plain ID, and trCount(count, "one", "other"). KeptText and AiFailure work like tr."""
    MARK = re.compile(r'\b(?:tr|KeptText|AiFailure|R\.string)\("|\b(?:trCount|KeptText\.count)\(')

    def __init__(self, slice_name):
        self.slice = slice_name
        self.entries = read(file_of(slice_name, 'en'))
        self.shared = read(file_of(SHARED, 'en'))
        self.taken = {name for s in slices() for name in read(file_of(s, 'en'))}

    def name_for(self, value, parts, wanted):
        if not wanted:
            for entries in (self.shared, self.entries):
                for name, old in entries.items():
                    if old == value:
                        return name
        prefix = '' if self.slice == SHARED else self.slice + '_'
        base = name = prefix + (wanted or slug(parts))
        number = 2
        while name in self.taken:
            if self.entries.get(name) == value:
                return name
            name = f'{base}_{number}'; number += 1
        self.taken.add(name)
        self.entries[name] = value
        return name

    def convert(self, source):
        out, at = '', 0
        while mark := self.MARK.search(source, at):
            open_bracket = source.index('(', mark.start())
            if not mark[0].endswith('"'):
                pieces = self.arguments(source, open_bracket)
                if len(pieces) < 3 or not pieces[1].startswith('"'):
                    out += source[at:mark.end()]; at = mark.end(); continue
                end = closing(source, open_bracket) + 1
                out += source[at:mark.end()] + self.count(pieces)
            else:
                parts, after = literal(source, mark.end() - 1)
                end = closing(source, open_bracket) + 1
                wanted = re.fullmatch(r'\s*,\s*"(\w+)"\s*', source[after:end - 1])
                if source[after:end - 1].strip() and not wanted:
                    raise ValueError(f'only one string fits in {source[mark.start():end]}')
                arguments = []
                parts = [((self.convert(p[0]),) if isinstance(p, tuple) else p) for p in parts]
                text = resource_text(parts, arguments)
                name = self.name_for(text, parts, wanted and wanted[1])
                call = f'R.string.{name}'
                if not mark[0].startswith('R.'):
                    call = f'{mark[0][:-1]}{", ".join([call] + arguments)})'
                elif arguments:
                    raise ValueError(f'R.string cannot hold values: {source[mark.start():end]}')
                out += source[at:mark.start()] + call
            at = end
        return out + source[at:]

    @staticmethod
    def arguments(source, open_bracket):
        end = closing(source, open_bracket)
        pieces, start, i = [], open_bracket + 1, open_bracket + 1
        while i < end:
            if source[i] == '"':
                i = literal(source, i)[1]
            elif source[i] in '([{':
                i = closing(source, i) + 1
            elif source[i] == ',':
                pieces.append(source[start:i].strip()); i += 1; start = i
            else:
                i += 1
        return pieces + [source[start:end].strip()]

    def count(self, pieces):
        count, one, other = pieces[:3]
        arguments = [count]
        texts = OrderedDict()
        for quantity, piece in (('one', one), ('other', other)):
            parts = [((self.convert(p[0]),) if isinstance(p, tuple) else p) for p in literal(piece, 0)[0]]
            texts[quantity] = resource_text(parts, arguments).replace('%1$s', '%1$d')
        name = self.name_for(texts, literal(other, 0)[0], pieces[3].strip('"') if len(pieces) > 3 else None)
        return f'{", ".join([f"R.plurals.{name}"] + arguments)})'


def extract(slice_name, files):
    extractor = Extractor(slice_name)
    converted = {Path(f): extractor.convert(Path(f).read_text(encoding='utf-8')) for f in files}
    write(file_of(slice_name, 'en'), extractor.entries)
    for path, text in converted.items():
        path.write_text(text, encoding='utf-8')
    print(f'{file_of(slice_name, "en").relative_to(ROOT)}: {len(extractor.entries)} entries')


# --- fill -------------------------------------------------------------------------------------------------------

def neutral(text):
    """The same for Tinycast's `%@ (%lld items)` and Droidcast's `%1$s (%2$d items)`. Case and quote style do not matter."""
    number = 0

    def mark(match):
        nonlocal number
        number += 1
        return '{%d}' % int(match[1] or number)
    text = re.sub(r'%(?:(\d+)\$)?(?:lld|ld|d|@|s)', mark, text)
    return text.replace('%%', '%').replace('’', "'").replace('“', '"').replace('”', '"').replace('Tinycast', 'Droidcast').casefold()


def translated(text, plural):
    """Tinycast's text with Android placeholders. [plural] marks the first one as the count."""
    number = 0

    def mark(match):
        nonlocal number
        number += 1
        position = int(match[1] or number)
        return f'%{position}${"d" if plural and position == 1 else "s"}'
    has_values = re.search(r'%(?:\d+\$)?(?:lld|ld|d|@)', text)
    text = re.sub(r'%(?:(\d+)\$)?(?:lld|ld|d|@)', mark, text)
    return (text if has_values else text.replace('%%', '%')).replace('Tinycast', 'Droidcast')


def tinycast(folder_path):
    found = {}
    for catalog in sorted(Path(folder_path).rglob('*.xcstrings')):
        for key, entry in json.loads(catalog.read_text(encoding='utf-8'))['strings'].items():
            places = entry.get('localizations', {})
            english = places.get('en', {})
            forms = {}
            for language in LANGUAGES:
                place = places.get('zh-Hans' if language == 'zh' else language, {})
                if 'substitutions' in place:
                    continue
                if plural := place.get('variations', {}).get('plural'):
                    forms[language] = {q: v['stringUnit']['value'] for q, v in plural.items()}
                elif unit := place.get('stringUnit'):
                    forms[language] = unit['value']
            source = english.get('variations', {}).get('plural', {}).get('other', english).get('stringUnit', {}).get('value', key)
            found.setdefault(neutral(source), (source, forms))
    return found


def fill(folder_path, verbose):
    catalog = tinycast(folder_path)
    added = 0
    for name_of_slice in slices():
        english = read(file_of(name_of_slice, 'en'))
        for language, quantities in LANGUAGES.items():
            translations = read(file_of(name_of_slice, language))
            for name, value in english.items():
                plural = isinstance(value, dict)
                source, forms = catalog.get(neutral(value['other'] if plural else value), (None, {}))
                form = forms.get(language)
                if name in translations or form is None or isinstance(form, dict) != plural:
                    continue
                translations[name] = OrderedDict((q, translated(form[q], True)) for q in quantities) if plural else translated(form, False)
                added += 1
                if verbose and language == 'de':
                    print(f'{name}: {source!r} -> {translations[name]!r}')
            write_translations(name_of_slice, language, translations)
    print(f'{added} translations taken from Tinycast')


# --- worksheets -------------------------------------------------------------------------------------------------
# One block for each string: its name and English after #, then one line for each language. \n stands for a new line.

def todo(only):
    for name_of_slice in [only] if only else slices():
        translations = {language: read(file_of(name_of_slice, language)) for language in LANGUAGES}
        for name, value in read(file_of(name_of_slice, 'en')).items():
            missing = [language for language in LANGUAGES if name not in translations[language]]
            if not missing:
                continue
            if isinstance(value, dict):
                print(f'# {name}\t' + ' | '.join(f'{q}: {t}' for q, t in value.items()).replace('\n', '\\n'))
                print('\n'.join(f'{language}.{q} ' for language in missing for q in LANGUAGES[language]))
            else:
                print(f'# {name}\t' + value.replace('\n', '\\n'))
                print('\n'.join(f'{language} ' for language in missing))


def apply(worksheet):
    names = {name: s for s in slices() for name in read(file_of(s, 'en'))}
    translations = {(s, language): read(file_of(s, language)) for s in slices() for language in LANGUAGES}
    name = None
    count = 0
    for number, line in enumerate(Path(worksheet).read_text(encoding='utf-8').splitlines(), 1):
        if line.startswith('#'):
            name = line[1:].split('\t')[0].split()[0]
            if name not in names:
                sys.exit(f'{worksheet}:{number}: no string is called {name}')
            continue
        key, _, text = line.partition(' ')
        text = text.strip().replace('\\n', '\n')
        if not text:
            continue
        language, _, quantity = key.partition('.')
        if language not in LANGUAGES or name is None:
            sys.exit(f'{worksheet}:{number}: start the line with one of {", ".join(LANGUAGES)}')
        entries = translations[names[name], language]
        if quantity:
            entries[name] = OrderedDict(entries[name] if isinstance(entries.get(name), dict) else {}, **{quantity: text})
        else:
            entries[name] = text
        count += 1
    for (name_of_slice, language), entries in translations.items():
        write_translations(name_of_slice, language, entries)
    print(f'{count} translations written')


# --- left -------------------------------------------------------------------------------------------------------

NOT_SHOWN = re.compile(r'(?:testTag|Regex|Log\.\w|trace|getString|putString|getSharedPreferences|TAG|keywords)\s*(?:\(|=)\s*$')


def shown_text(source):
    """Literals that look like words for people: a capital first, or several words. A guess, only good for planning."""
    i = 0
    while i < len(source):
        if source.startswith('//', i):
            i = source.find('\n', i)
            if i < 0:
                return
        elif source.startswith('/*', i):
            i = source.index('*/', i) + 2
        elif source.startswith('"""', i):
            i = source.index('"""', i + 3) + 3
        elif source[i] == "'" and (m := re.match(r"'(\\u....|\\.|[^\\'])'", source[i:])):
            i += len(m[0])
        elif source[i] == '"':
            parts, end = literal(source, i)
            text = ''.join(p if isinstance(p, str) else '…' for p in parts)
            words = re.findall(r"[A-Za-z’']{2,}", text)
            looks = (len(words) > 1 and ' ' in text and not re.search(r'[{}<>=]|[a-z-]+: ?[^ ]+;|^[a-z0-9 ]+$', text)) or re.fullmatch(r'[A-Z][a-z]+[….]?', text)
            if looks and not NOT_SHOWN.search(source[max(0, i - 40):i]):
                yield text
            for part in parts:
                if isinstance(part, tuple):
                    yield from shown_text(part[0])
            i = end
        else:
            i += 1


def left():
    total = 0
    counts = {p.relative_to(SOURCE): len(list(shown_text(p.read_text(encoding='utf-8')))) for p in SOURCE.rglob('*.kt')}
    for path, count in sorted(counts.items(), key=lambda item: (-item[1], str(item[0]))):
        if count:
            print(f'{count:5} {path}'); total += count
    print(f'{total:5} in all')


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest='command', required=True)
    p = commands.add_parser('extract'); p.add_argument('slice'); p.add_argument('files', nargs='+')
    p = commands.add_parser('fill'); p.add_argument('--tinycast', required=True); p.add_argument('--verbose', action='store_true')
    p = commands.add_parser('todo'); p.add_argument('slice', nargs='?')
    p = commands.add_parser('apply'); p.add_argument('worksheet')
    commands.add_parser('left')
    a = parser.parse_args()
    if a.command == 'extract':
        extract(a.slice, a.files)
    elif a.command == 'fill':
        fill(a.tinycast, a.verbose)
    elif a.command == 'todo':
        todo(a.slice)
    elif a.command == 'apply':
        apply(a.worksheet)
    else:
        left()


if __name__ == '__main__':
    main()
