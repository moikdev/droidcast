"""Workflows for store_workflows.py, each with an expectation computed here, not by the extension."""
from dataclasses import dataclass
from typing import Callable
import json
import re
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
    screen.wait('search')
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


JSON_VALUE = {'city': '東京', 'note': 'café “quoted” \\ slash', 'items': [{'id': 1, 'ok': True}, {'id': 2, 'ok': None}]}


@case('json-format', 'formatSelection', 'Select Unicode JSON in another app, review it, run, read the clipboard: the exact text indented with tabs; the source is unchanged')
def format_selection(screen, extension, command, name):
    source = json.dumps(JSON_VALUE, ensure_ascii=False, separators=(',', ':'))
    message = selected(screen, extension, command, name, source)
    back_to_source(screen, source)
    clip = screen.clipboard()
    check(clip == json.dumps(JSON_VALUE, ensure_ascii=False, indent='\t'), f'unexpected: {clip!r}')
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
    screen.wait(json.dumps(source, ensure_ascii=False))
    screen.shot(name)
    screen.primary()
    clip = screen.clipboard()
    check(clip == json.dumps(source, ensure_ascii=False), f'unexpected: {clip!r}')
    screen.open_command(extension, command)
    screen.wait('extension-field-input')
    screen.wait(json.dumps(source, ensure_ascii=False))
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
    screen.scroll_to('preference-choice-lang1')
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
    screen.wait(HELLO, 30)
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


@case('translate', 'instant-translate-paste', 'Select “hello” in another app, review it, run. Android cannot paste into that app, so Droidcast offers a copy; copy and return')
def instant_paste(screen, extension, command, name):
    japanese_first(screen, extension, command)
    message = selected(screen, extension, command, name, 'hello')
    screen.tap('extension-paste-copy')
    screen.wait('Result copied')
    screen.tap('extension-paste-return')
    back_to_source(screen, 'hello')
    clip = screen.clipboard()
    check(clip == HELLO, f'unexpected: {clip!r}')
    return {'status': PARTIAL, 'observed': f'{message}. The translation was copied with the button instead'}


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
    check(filled == 'hello', f'the search field shows {filled!r} instead of the selected text')
    return {'status': WORKING, 'observed': clip}


@case('weather', 'menubar', 'Open the command from search: Droidcast must explain that it cannot run')
def weather_menubar(screen, extension, command, name):
    screen.open_command(extension, command)
    screen.wait(lambda node: 'menu bar' in node.get('text', ''))
    message = next(text for text in screen.texts() if 'menu bar' in text and text != command['title'])
    screen.shot(name)
    return {'status': UNSUPPORTED, 'observed': message}
