"""Workflows for store_workflows.py, each with an expectation computed here, not by the extension."""
from dataclasses import dataclass
from typing import Callable
from xml.etree import ElementTree
import calendar
import datetime
import json
import re
import urllib.request
import uuid

from store_workflows import FAILED, PARTIAL, UNSUPPORTED, WORKING, WorkflowError, check

SENTINEL = 'Owned clipboard sentinel'
CROCKFORD = '0123456789ABCDEFGHJKMNPQRSTVWXYZ'
# Published example from the TypeID specification.
SPEC_TYPEID, SPEC_UUID = 'prefix_01h455vb4pex5vsknk084sn02q', '01890a5d-ac96-774b-bcce-b302099a8057'


@dataclass
class Case:
    extension: str
    command: str
    workflow: str
    run: Callable


CASES = []


def case(extension, command, workflow):
    def add(function):
        CASES.append(Case(extension, command, workflow, function))
        return function
    return add


def crockford(value):
    number = 0
    for character in value.upper():
        number = number * 32 + CROCKFORD.index(character)
    return number


def typeid_suffix(value):
    number, text = uuid.UUID(value).int, ''
    for _ in range(26):
        text, number = CROCKFORD[number % 32].lower() + text, number // 32
    return text


def device_ms(screen):
    return int(screen.shell('date +%s%3N').strip())


def no_view(screen, extension, command, name, arguments=None):
    """Run a no-view command over a known clipboard and read what it left there."""
    screen.set_clipboard(SENTINEL)
    before = device_ms(screen)
    screen.open_command(extension, command)
    if arguments is not None:
        screen.run_with(arguments)
    message = screen.completion()
    after = device_ms(screen)
    screen.shot(name)
    screen.tap('extension-completion-return')
    screen.wait(lambda node: node.get('text') == command['title'])
    clip = screen.clipboard()
    check(clip != SENTINEL, f'the clipboard did not change; the command said: {message}')
    return message, clip, before, after


def selected(screen, extension, command, name, text):
    """Run a no-view command on reviewed text and return to the unchanged source."""
    screen.set_clipboard(SENTINEL)
    screen.run_selected(extension, command, text)
    message = screen.completion()
    screen.shot(name)
    return message


def back_to_source(screen, text):
    for _ in range(4):
        if screen.find('edit'):
            break
        screen.keys('BACK')
    check(screen.text('edit') == text, 'the source text changed')


def lines(clip, count):
    values = clip.replace('\r', '').split('\n')
    check(len(values) == count and len(set(values)) == count, f'expected {count} distinct lines, got {len(values)}')
    return values


@case('uuid-generator', 'generateV7', 'Type a count of 3, run, read the clipboard: three distinct UUIDs with version 7, the RFC variant and a time inside the run')
def generate_v7(screen, extension, command, name):
    message, clip, before, after = no_view(screen, extension, command, name, {'numberOfUUIDsToGenerate': '3'})
    for value in lines(clip, 3):
        parsed = uuid.UUID(value)
        check(str(parsed) == value and parsed.version == 7 and parsed.variant == uuid.RFC_4122, f'not a UUID v7: {value}')
        check(before - 1 <= parsed.int >> 80 <= after + 1, f'time outside the run: {value}')
    return {'status': WORKING, 'observed': message}


@case('uuid-generator', 'generateUlid', 'Type a count of 3, run, read the clipboard: three distinct, increasing ULIDs with a time inside the run')
def generate_ulid(screen, extension, command, name):
    message, clip, before, after = no_view(screen, extension, command, name, {'numberOfULIDsToGenerate': '3'})
    values = lines(clip, 3)
    for value in values:
        check(re.fullmatch('[0-7][' + CROCKFORD + ']{25}', value), f'not a ULID: {value}')
        check(before - 1 <= crockford(value) >> 80 <= after + 1, f'time outside the run: {value}')
    check(values == sorted(values), 'ULIDs are not increasing')
    return {'status': WORKING, 'observed': message}


@case('uuid-generator', 'generateTypeID', 'Type the prefix “user” and a count of 2, run, read the clipboard: two TypeIDs whose suffix decodes to a UUID v7 made during the run')
def generate_typeid(screen, extension, command, name):
    message, clip, before, after = no_view(screen, extension, command, name, {'prefix': 'user', 'numberOfUUIDsToGenerate': '2'})
    for value in lines(clip, 2):
        check(re.fullmatch('user_[0-7][' + CROCKFORD.lower() + ']{25}', value), f'not a TypeID: {value}')
        parsed = uuid.UUID(int=crockford(value.removeprefix('user_')))
        check(parsed.version == 7 and before - 1 <= parsed.int >> 80 <= after + 1, f'suffix is not a fresh UUID v7: {value}')
    return {'status': WORKING, 'observed': message}


@case('uuid-generator', 'parseTypeID', 'Type the example from the TypeID specification, run, read the clipboard: the UUID the specification gives')
def parse_typeid(screen, extension, command, name):
    message, clip, _, _ = no_view(screen, extension, command, name, {'typeID': SPEC_TYPEID})
    check(clip == SPEC_UUID, f'expected {SPEC_UUID}, got {clip}')
    return {'status': WORKING, 'observed': message}


@case('uuid-generator', 'formatUuid', 'Type a UUID in capitals without hyphens, run, read the clipboard: the same digits with hyphens')
def format_uuid(screen, extension, command, name):
    message, clip, _, _ = no_view(screen, extension, command, name, {'uuid': '550E8400E29B41D4A716446655440000'})
    check(clip == '550E8400-E29B-41D4-A716-446655440000', f'unexpected: {clip}')
    return {'status': WORKING, 'observed': message}


@case('uuid-generator', 'packTypeID', 'Type the prefix “order” and a UUID, run, read the clipboard: the TypeID computed from the specification')
def pack_typeid(screen, extension, command, name):
    value = 'f81d4fae-7dec-11d0-a765-00a0c91e6bf6'
    message, clip, _, _ = no_view(screen, extension, command, name, {'suffix': 'order', 'uuid': value})
    check(clip == 'order_' + typeid_suffix(value), f'unexpected: {clip}')
    return {'status': WORKING, 'observed': message}


# The extension formats with js-beautify, which keeps `[{` together. This text comes from running
# the separate Python port of js-beautify on the same value.
JSON_FORMATTED = '''{
\t"city": "東京",
\t"note": "café “quoted” \\\\ slash",
\t"items": [{
\t\t"id": 1,
\t\t"ok": true
\t}, {
\t\t"id": 2,
\t\t"ok": null
\t}]
}'''
JSON_VALUE = {'city': '東京', 'note': 'café “quoted” \\ slash', 'items': [{'id': 1, 'ok': True}, {'id': 2, 'ok': None}]}


@case('json-format', 'formatSelection', 'Select Unicode JSON in another app, review it, run, read the clipboard: the exact text indented with tabs; the source is unchanged')
def format_selection(screen, extension, command, name):
    source = json.dumps(JSON_VALUE, ensure_ascii=False, separators=(',', ':'))
    message = selected(screen, extension, command, name, source)
    back_to_source(screen, source)
    clip = screen.clipboard()
    check(clip == JSON_FORMATTED and json.loads(clip) == JSON_VALUE, f'unexpected: {clip!r}')
    return {'status': WORKING, 'observed': message}


JSON_LINES = [{'n': 1, 'text': '東京'}, {'n': 2, 'text': 'a\nb'}, [3, None, 'é']]


@case('json-format', 'formatJsonLines', 'Paste a Unicode JSON array into the form, choose View Result, copy it: one compact JSON value on each line')
def format_json_lines(screen, extension, command, name):
    screen.set_clipboard(json.dumps(JSON_LINES, ensure_ascii=False, indent=1))
    screen.open_command(extension, command)
    screen.tap('extension-field-input')
    screen.combo('CTRL_LEFT', 'V')
    screen.action('View Result')
    screen.wait('extension-detail')
    screen.shot(name)
    screen.primary()
    clip = screen.clipboard()
    check(clip == '\n'.join(json.dumps(value, ensure_ascii=False, separators=(',', ':')) for value in JSON_LINES), f'unexpected: {clip!r}')
    return {'status': WORKING, 'observed': 'Copied three lines'}


@case('json-format', 'formatToJsonValue', 'Paste text with quotes, a backslash, a line break and Japanese, copy it: the exact JSON string. Open the command again: the text is still there')
def format_to_json_value(screen, extension, command, name):
    source = 'He said "hi" \\ 東京\nsecond line'
    screen.set_clipboard(source)
    screen.open_command(extension, command)
    screen.tap('extension-field-input')
    screen.combo('CTRL_LEFT', 'V')
    screen.wait('extension-field-input')
    screen.reveal(json.dumps(source, ensure_ascii=False))
    screen.shot(name)
    screen.primary()
    clip = screen.clipboard()
    check(clip == json.dumps(source, ensure_ascii=False), f'unexpected: {clip!r}')
    screen.open_command(extension, command)
    screen.wait('extension-field-input')
    screen.reveal(json.dumps(source, ensure_ascii=False))
    return {'status': WORKING, 'observed': 'Copied the JSON string; it was kept after the app was stopped and opened again'}


def sentences(text):
    return [value for value in re.split(r'(?<=\.)\s+', text.strip()) if value]


@case('lorem-ipsum', 'paragraphs', 'Type 3, run, read the clipboard: three paragraphs of 4 to 8 sentences')
def paragraphs(screen, extension, command, name):
    message, clip, _, _ = no_view(screen, extension, command, name, {'numberOfParagraphs': '3'})
    values = clip.replace('\r', '').split('\n\n')
    check(len(values) == 3 and all(4 <= len(sentences(value)) <= 8 for value in values), f'unexpected: {[len(sentences(v)) for v in values]}')
    return {'status': WORKING, 'observed': message}


@case('lorem-ipsum', 'sentences', 'Type 5, run, read the clipboard: five sentences of 4 to 16 words')
def sentence_count(screen, extension, command, name):
    message, clip, _, _ = no_view(screen, extension, command, name, {'numberOfSentences': '5'})
    values = sentences(clip)
    check(len(values) == 5 and all(4 <= len(value.split()) <= 16 for value in values), f'unexpected: {clip}')
    return {'status': WORKING, 'observed': message}


@case('lorem-ipsum', 'ai-generate', 'Type a topic and run. AI is not available to extensions, so the command must say so and leave the clipboard alone')
def ai_generate(screen, extension, command, name):
    screen.set_clipboard(SENTINEL)
    screen.open_command(extension, command)
    screen.run_with({'topic': 'tea'})
    message = screen.completion()
    screen.shot(name)
    check(screen.clipboard() == SENTINEL, 'the clipboard changed')
    return {'status': FAILED, 'observed': message}


def japanese_first(screen, extension, command):
    """Choose Japanese then English in the native preferences screen, once for the extension."""
    if getattr(screen, 'translate_ready', False):
        return
    form = next(item for item in extension['commands'] if item['name'] == 'translate-form')
    screen.open_command(extension, form)
    screen.tap('extension-preferences')
    screen.reveal('preference-choice-lang1')
    screen.tap('preference-choice-lang1')
    screen.tap('inline-menu-search')
    screen.type('Japanese')
    screen.tap(lambda node: node.get('text') == 'Japanese' and 'search' not in node.get('resource-id', ''))
    screen.shot('translate-preferences')
    screen.tap('run-extension-setup')
    screen.wait('extension-form')
    screen.translate_ready = True


HELLO = 'こんにちは'


@case('translate', 'translate-form', 'Choose Japanese in the preferences, type “hello”, wait for the translation, copy it')
def translate_form(screen, extension, command, name):
    japanese_first(screen, extension, command)
    screen.set_clipboard(SENTINEL)
    screen.open_command(extension, command)
    screen.enter('extension-field-text', 'hello')
    screen.reveal(HELLO)
    screen.shot(name)
    screen.primary()
    check(screen.clipboard() == HELLO, 'the translation was not copied')
    return {'status': WORKING, 'observed': HELLO}


@case('translate', 'instant-translate-copy', 'Select “hello” in another app, review it, run, read the clipboard: the Japanese greeting; the source is unchanged')
def instant_copy(screen, extension, command, name):
    japanese_first(screen, extension, command)
    message = selected(screen, extension, command, name, 'hello')
    back_to_source(screen, 'hello')
    clip = screen.clipboard()
    check(clip == HELLO, f'the command said {message!r}; clipboard {clip!r}')
    return {'status': WORKING, 'observed': message}


def pasted_over(screen, extension, command, name, text, expected):
    """With Paste into apps on, the command asks. Cancel leaves the clipboard alone; Paste replaces the selection."""
    screen.allow_paste()
    screen.set_clipboard(SENTINEL)
    screen.run_selected(extension, command, text, paste=True)
    title = screen.paste_question(extension, expected)
    screen.shot(name)
    screen.tap('Cancel')
    refused = screen.completion()
    screen.shot(name + '-cancelled')
    clip = screen.clipboard()
    check(clip == SENTINEL, f'after Cancel the clipboard holds {clip!r}')
    screen.run_selected(extension, command, text, paste=True)
    screen.paste_question(extension, expected)
    screen.tap_with_service('Paste')
    screen.shot(name + '-pasted')
    screen.wait(expected)
    value = screen.text('edit')
    check(value == expected, f'the other app holds {value!r}')
    return {'status': WORKING, 'observed': f'{title} Cancel: {refused}. Paste: the other app holds {value}'}


@case('translate', 'instant-translate-paste', 'Turn on Paste into apps. Select “hello” in another app, review it, run, choose Cancel in the question: nothing is copied. Run it again and choose Paste: the Japanese greeting replaces the selection')
def instant_paste(screen, extension, command, name):
    japanese_first(screen, extension, command)
    return pasted_over(screen, extension, command, name, 'hello', HELLO)


@case('translate', 'instant-translate-view', 'Select “hello” in another app, review it, run: the Japanese greeting is shown; the source is unchanged')
def instant_view(screen, extension, command, name):
    japanese_first(screen, extension, command)
    screen.run_selected(extension, command, 'hello')
    screen.wait(HELLO, 30)
    screen.shot(name)
    message = screen.completion()
    back_to_source(screen, 'hello')
    return {'status': WORKING, 'observed': message}


def translated_rows(screen, name):
    row = screen.wait(HELLO, 30)
    screen.shot(name)
    check(row, 'no Japanese row')


@case('translate', 'translate', 'Type “hello” in the search field, wait for the Japanese row, copy it')
def translate(screen, extension, command, name):
    japanese_first(screen, extension, command)
    screen.set_clipboard(SENTINEL)
    screen.open_command(extension, command)
    screen.enter('extension-search', 'hello')
    translated_rows(screen, name)
    screen.primary()
    clip = screen.clipboard()
    check(clip == HELLO, f'unexpected: {clip!r}')
    return {'status': WORKING, 'observed': clip}


@case('translate', 'quick-translate-view', 'Type “hello” in the search field, wait for the Japanese and English rows, copy the first')
def quick_translate_view(screen, extension, command, name):
    return translate(screen, extension, command, name)


@case('translate', 'quick-translate', 'Select “hello” in another app, review it, run: the results command opens with the text already filled in; copy the Japanese row')
def quick_translate(screen, extension, command, name):
    japanese_first(screen, extension, command)
    screen.set_clipboard(SENTINEL)
    screen.run_selected(extension, command, 'hello')
    screen.wait('extension-search', 45)
    translated_rows(screen, name)
    filled = screen.text('extension-search')
    screen.primary()
    back_to_source(screen, 'hello')
    clip = screen.clipboard()
    check(clip == HELLO, f'unexpected: {clip!r}')
    if filled != 'hello':
        return {'status': PARTIAL, 'observed': f'{clip} shown and copied, but the search field shows {filled!r} instead of the selected text'}
    return {'status': WORKING, 'observed': clip}


@case('weather', 'menubar', 'Open the command from search: Droidcast must explain that it cannot run')
def weather_menubar(screen, extension, command, name):
    screen.open_command(extension, command)
    screen.wait(lambda node: 'menu bar' in node.get('text', ''))
    message = next(text for text in screen.texts() if 'menu bar' in text and text != command['title'])
    screen.shot(name)
    return {'status': UNSUPPORTED, 'observed': message}


# Popular extensions that need no key or account.

def wait_text(screen, part, seconds=20):
    return screen.wait(lambda node: part in node.get('text', ''), seconds)['text']


@case('change-case', 'convert-kebab-case', 'Turn on Paste into apps. Select “Hello Big World” in another app, review it, run with the default Paste action, choose Cancel in the question: nothing is copied. Run it again and choose Paste: the converted text replaces the selection')
def kebab_case(screen, extension, command, name):
    return pasted_over(screen, extension, command, name, 'Hello Big World', 'hello-big-world')


@case('change-case', 'change-case', 'Copy “hello big world”, open the list, find Constant Case, copy it')
def change_case(screen, extension, command, name):
    screen.set_clipboard('hello big world')
    screen.open_command(extension, command)
    screen.enter('extension-search', 'Constant')
    screen.wait('HELLO_BIG_WORLD')
    screen.shot(name)
    screen.action('Copy to Clipboard')
    clip = screen.clipboard()
    check(clip == 'HELLO_BIG_WORLD', f'unexpected: {clip!r}')
    return {'status': WORKING, 'observed': clip}


@case('word-count', 'count', 'Copy two lines of text, open the form: characters, words, sentences and paragraphs match a hand count. Turn off whitespace: the characters without spaces')
def word_count(screen, extension, command, name):
    text = 'One two three. Four five!\nSix seven.'
    screen.set_clipboard(text)
    screen.open_command(extension, command)
    wait_text(screen, f'{len(text)} characters · 7 words')
    wait_text(screen, '3 sentences · 2 paragraphs')
    screen.shot(name)
    screen.action('Toggle Whitespace')
    wait_text(screen, f'{len("".join(text.split()))} characters · 7 words')
    return {'status': WORKING, 'observed': f'{len(text)} characters · 7 words, 3 sentences · 2 paragraphs'}


@case('unix-timestamp', 'current-timestamp', 'Run, read the clipboard: the time of the run in seconds')
def current_timestamp(screen, extension, command, name):
    message, clip, before, after = no_view(screen, extension, command, name)
    check(clip.isdigit() and before // 1000 <= int(clip) <= after // 1000, f'unexpected: {clip}')
    return {'status': WORKING, 'observed': message}


@case('unix-timestamp', 'timestamp-to-date', 'Type 1700000000, convert: 14 November 2023, 10:13:20 PM UTC')
def timestamp_to_date(screen, extension, command, name):
    screen.open_command(extension, command)
    screen.enter('extension-field-timestamp', '1700000000')
    screen.primary()
    message = wait_text(screen, 'Nov 14, 2023').replace('\u202f', ' ')
    screen.shot(name)
    check('10:13:20 PM UTC' in message, f'unexpected: {message}')
    return {'status': WORKING, 'observed': message}


@case('unix-timestamp', 'date-to-timestamp', 'Type 2026-02-03 04:05:06 into six fields, convert, read the clipboard: the UTC time in seconds')
def date_to_timestamp(screen, extension, command, name):
    screen.set_clipboard(SENTINEL)
    screen.open_command(extension, command)
    for field, value in {'year': '2026', 'month': '2', 'day': '3', 'hours': '4', 'minutes': '5', 'seconds': '6'}.items():
        screen.enter('extension-field-' + field, value)
    screen.primary()
    wait_text(screen, 'Copied to clipboard')
    screen.shot(name)
    clip = screen.clipboard()
    expected = str(calendar.timegm((2026, 2, 3, 4, 5, 6)))
    check(clip == expected, f'expected {expected}, got {clip}')
    return {'status': WORKING, 'observed': clip}


def check_password(value, length):
    check(len(value) == length and re.fullmatch(r'[a-zA-Z2-9!@#$*^&%]+', value), f'unexpected password shape of length {len(value)}')
    check(re.search('[2-9]', value) and re.search(r'[!@#$*^&%]', value), 'no digit or no special character')


@case('password-generator', 'copy-random-password', 'Run twice, read the clipboard: two different 16-character passwords with a digit and a special character')
def copy_password(screen, extension, command, name):
    message, first, _, _ = no_view(screen, extension, command, name)
    _, second, _, _ = no_view(screen, extension, command, name)
    check_password(first, 16)
    check_password(second, 16)
    check(first != second, 'the same password twice')
    return {'status': WORKING, 'observed': message}


@case('password-generator', 'generate-random-password', 'Type a length of 24, turn off special characters, generate, read the clipboard: 24 letters and digits')
def generate_password(screen, extension, command, name):
    screen.set_clipboard(SENTINEL)
    screen.open_command(extension, command)
    screen.enter('extension-field-length', '24')
    screen.reveal('extension-checkbox-useChars')
    screen.tap('extension-checkbox-useChars')
    screen.primary()
    wait_text(screen, 'Copied Password')
    screen.shot(name)
    clip = screen.clipboard()
    check(re.fullmatch('[a-zA-Z2-9]{24}', clip) and re.search('[2-9]', clip), f'unexpected password shape of length {len(clip)}')
    return {'status': WORKING, 'observed': 'Copied 24 letters and digits'}


@case('cron-description', 'index', 'Type “30 4 * * 1”: the description and the next Monday at 4:30; copy the description. Then a wrong expression shows an error')
def cron_description(screen, extension, command, name):
    expected = 'At 04:30 AM, only on Monday'
    screen.set_clipboard(SENTINEL)
    screen.open_command(extension, command)
    screen.enter('extension-field-cron', '30 4 * * 1')
    screen.reveal(expected)
    screen.wait(expected)
    screen.shot(name)
    screen.primary()
    clip = screen.clipboard()
    check(clip == expected, f'unexpected: {clip!r}')
    now = datetime.datetime.fromtimestamp(device_ms(screen) / 1000, datetime.timezone.utc)
    offset = screen.shell('date +%z').strip()
    local = now.astimezone(datetime.datetime.strptime(offset, '%z').tzinfo)
    monday = local.replace(hour=4, minute=30, second=0) + datetime.timedelta(days=-local.weekday() % 7)
    if monday <= local:
        monday += datetime.timedelta(days=7)
    screen.open_command(extension, command)
    screen.enter('extension-field-cron', '30 4 * * 1')
    shown = lambda node: f'{monday:%b} {monday.day}, {monday.year}' in node.get('text', '') and '4:30:00' in node['text']
    screen.reveal(shown)
    screen.enter('extension-field-cron', '99 4 * * 1')
    screen.wait('Invalid expression')
    return {'status': WORKING, 'observed': f'{expected}; next run {monday:%Y-%m-%d} 4:30; an invalid expression says so'}


@case('diff-checker', 'check-diff', 'Type two three-line texts that differ in the second line, find the difference: one removed and one added line')
def check_diff(screen, extension, command, name):
    screen.open_command(extension, command)
    for field, words in {'original': ('alpha', 'beta', 'gamma'), 'changed': ('alpha', 'delta', 'gamma')}.items():
        screen.enter('extension-field-' + field, '\n'.join(words))
    screen.primary()
    message = wait_text(screen, 'delta')
    screen.shot(name)
    check(message.rstrip('\n').split('\n') == ['  alpha', '- beta', '+ delta', '  gamma'], f'unexpected: {message!r}')
    return {'status': WORKING, 'observed': 'One removed and one added line'}


def feed():
    request = urllib.request.Request('https://hnrss.org/frontpage?count=30', headers={'User-Agent': 'DroidcastBundleSnapshot/0.1'})
    with urllib.request.urlopen(request, timeout=20) as response:
        items = ElementTree.fromstring(response.read(2_000_000)).iter('item')
    return {item.findtext('title').strip(): item.findtext('link') for item in items}


@case('hacker-news', 'frontpage', 'Open the front page: the listed stories are those of the same public feed; copy the first link')
def hacker_news(screen, extension, command, name):
    screen.set_clipboard(SENTINEL)
    screen.open_command(extension, command)
    try:
        screen.wait('extension-row-0', 30)
    except WorkflowError:
        screen.shot(name)
        return {'status': FAILED, 'observed': ' / '.join(screen.texts())}
    links = feed()
    screen.shot(name)
    shown = [text for text in screen.texts() if text in links]
    check(len(shown) >= 3, f'the list does not match the feed: {screen.texts()}')
    screen.action('Copy Link')
    clip = screen.clipboard()
    check(clip == links[shown[0]], f'unexpected: {clip!r}')
    return {'status': WORKING, 'observed': f'{len(shown)} visible stories match the feed'}


@case('unicode-symbols', 'index', 'Search “snowman” in the grid, copy the first symbol: U+2603. Open the command again: it comes first, as a recently used symbol')
def unicode_symbols(screen, extension, command, name):
    screen.set_clipboard(SENTINEL)
    screen.open_command(extension, command)
    screen.enter('extension-search', 'snowman')
    screen.wait(lambda node: 'Snowman' in node.get('text', '') + node.get('content-desc', ''))
    screen.shot(name)
    pictures = 'Image unavailable' not in screen.texts()
    screen.action('Copy Character to Clipboard')
    clip = screen.clipboard()
    check(clip == '\u2603', f'unexpected: {clip!r}')
    screen.open_command(extension, command)
    screen.wait(lambda node: 'Snowman' in node.get('text', '') + node.get('content-desc', ''))
    observed = 'Copied U+2603; listed first after the app was opened again'
    return {'status': WORKING if pictures else PARTIAL, 'observed': observed + ('' if pictures else ', but every symbol says “Image unavailable”')}


@case('todo-list', 'index', 'Type “Buy tea”, create it, stop the app and open the command again: the item is still there; mark it as completed and open the command once more: it is still completed')
def todo_list(screen, extension, command, name):
    screen.open_command(extension, command)
    screen.enter('extension-search', 'Buy tea')
    screen.primary()
    screen.wait('extension-row-0')
    screen.open_command(extension, command)
    screen.wait('extension-row-0')
    check('Buy tea' in screen.texts(), f'the item was not kept: {screen.texts()}')
    screen.shot(name)
    screen.action('Mark as Completed')
    screen.wait('Mark as Uncompleted')
    screen.open_command(extension, command)
    screen.wait('Mark as Uncompleted')
    return {'status': WORKING, 'observed': 'The item and its completion were kept each time the app was stopped'}


def show_detail(screen, row):
    """A wide screen shows the detail beside the list, a phone after a tap on the row."""
    screen.wait(row, 60)
    screen.tap(row)


@case('xkcd', 'index', 'Find comic 2347: its title, text and picture; open the command again: Last Viewed shows the same comic')
def xkcd(screen, extension, command, name):
    screen.open_command(extension, command)
    screen.wait('extension-row-0', 60)
    screen.enter('extension-search', '2347')
    show_detail(screen, 'Comic #2347')
    wait_text(screen, 'Dependency - #2347', 30)
    screen.wait('extension-detail-image-content', 30)
    screen.shot(name)
    screen.open_command(extension, command)
    screen.wait('extension-row-0', 60)
    show_detail(screen, 'Last Viewed')
    wait_text(screen, 'Dependency - #2347', 30)
    return {'status': WORKING, 'observed': 'Dependency, kept as Last Viewed after the app was stopped'}
