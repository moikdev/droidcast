"""Batch 003: the first 20 usable extensions of the Raycast Store's own ranking, one workflow each."""
import base64
import datetime
import json
import re
import subprocess
import sys
import tempfile
import time
import urllib.parse
import urllib.request
import uuid
import zoneinfo
from xml.etree import ElementTree

from store_workflow_cases import SENTINEL, case, device_ms, wait_text
from store_workflows import FAILED, PARTIAL, WORKING, WorkflowError, check


def public(url):
    """The same public address the extension reads, asked for separately and without any identity."""
    request = urllib.request.Request(url, headers={'User-Agent': 'DroidcastBundleSnapshot/0.1'})
    with urllib.request.urlopen(request, timeout=20) as response:
        return response.read(4_000_000)


def start(screen, extension, command, arguments=None, preferences=None, choices=None):
    """Open a command. Its setup screen, when there is one, gets the given values and Run."""
    screen.set_clipboard(SENTINEL)
    screen.open_command(extension, command)
    limit = time.monotonic() + 20
    while time.monotonic() < limit:
        nodes = screen.nodes()
        if screen.find('extension-configuration', nodes):
            for name, value in (preferences or {}).items():
                screen.enter('preference-' + name, value)
            for name, title in (choices or {}).items():
                choose(screen, 'preference-choice-' + name, title)
            screen.run_with(arguments or {})
            return
        if screen.find('extension-back', nodes):
            return
        time.sleep(.3)
    raise WorkflowError('the command did not open')


def copied(screen, title):
    screen.action(title)
    clip = screen.clipboard()
    check(clip != SENTINEL, f'“{title}” did not change the clipboard')
    return clip


def scroll(screen, tag):
    left, top, right, bottom = map(int, re.findall(r'\d+', screen.wait(tag)['bounds']))
    screen.shell(f'input swipe {(left + right) // 2} {bottom - 60} {(left + right) // 2} {top + 60} 500')
    time.sleep(.7)


def scroll_to(screen, selector):
    for _ in range(20):
        if screen.find(selector):
            return
        scroll(screen, 'extension-list')
    raise WorkflowError('the row is not in the list')


def answer(screen, nodes, *buttons):
    """Tap what these nodes show. The question may be gone by the next look at the screen."""
    node = next(filter(None, (screen.find(button, nodes) for button in buttons)), None)
    if node:
        screen.shell('input tap {} {}'.format(*screen.center(node)))
        time.sleep(.7)


def address(screen, part, seconds=40):
    """Where the browser went. Its first-run questions are answered without an account."""
    limit = time.monotonic() + seconds
    text = ''
    while time.monotonic() < limit:
        nodes = screen.nodes()
        answer(screen, nodes, 'Use without an account', 'No thanks', 'Got it')
        bar = screen.find('url_bar', nodes)
        text = bar.get('text', '') if bar else text
        if part in text:
            return text
        time.sleep(1)
    raise WorkflowError(f'the browser did not open {part}; it shows {text!r}')


def query(url):
    return dict(urllib.parse.parse_qsl(urllib.parse.urlsplit(url).query))


@case('google-search', 'index', 'Type “tokyo tower”: the suggestions are those the same public service gives; copy the address of the first row; choose it: the browser opens that search')
def google_search(screen, extension, command, name):
    start(screen, extension, command)
    screen.enter('extension-search', 'tokyo tower')
    screen.wait('extension-row-2', 30)
    offered = json.loads(public('https://suggestqueries.google.com/complete/search?hl=en-US&output=chrome&ie=utf-8&oe=utf-8&q=tokyo%20tower'))[1]
    shown = [text for text in screen.texts() if text in offered]
    screen.shot(name)
    check(len(shown) >= 3, f'the list does not match the suggestions: {screen.texts()}')
    clip = copied(screen, 'Copy URL to Clipboard')
    check(clip.startswith('https://www.google.com/search?') and query(clip)['q'] == 'tokyo tower', f'unexpected: {clip!r}')
    start(screen, extension, command)
    screen.enter('extension-search', 'tokyo tower')
    screen.wait('extension-row-2', 30)
    screen.primary()
    address(screen, 'google.com/search?q=tokyo')
    return {'status': WORKING, 'observed': f'{len(shown)} visible suggestions match; the search opened in the browser'}


@case('gif-search', 'search', 'Search “cat”: pictures appear; copy the first link: it serves a GIF')
def gif_search(screen, extension, command, name):
    start(screen, extension, command)
    screen.enter('extension-search', 'cat')
    screen.wait('extension-grid-cell-0', 40)
    screen.wait('extension-grid-image-0', 40)
    time.sleep(4)
    check('Image unavailable' not in screen.texts(), 'pictures are unavailable')
    screen.shot(name)
    clip = copied(screen, 'Copy GIF Link')
    check(clip.startswith('https://'), f'unexpected: {clip!r}')
    check(public(clip)[:4] == b'GIF8', 'the link does not serve a GIF')
    return {'status': WORKING, 'observed': 'The copied link serves a GIF'}


@case('youtube', 'quick-search', 'Type “tokyo tower” without an API key, copy the address, then search: YouTube opens with that search')
def youtube_quick(screen, extension, command, name):
    start(screen, extension, command)
    screen.enter('extension-search', 'tokyo tower')
    screen.wait('extension-row-0')
    screen.shot(name)
    clip = copied(screen, 'Copy URL')
    check(urllib.parse.urlsplit(clip).hostname == 'www.youtube.com' and query(clip)['search_query'] == 'tokyo tower', f'unexpected: {clip!r}')
    for _ in range(3):
        # The first start of the YouTube app can end on its home page. While it stays open, Android only shows
        # that page again for the same address.
        screen.shell('am force-stop com.google.android.youtube')
        start(screen, extension, command)
        screen.enter('extension-search', 'tokyo tower')
        screen.wait('extension-row-0')
        screen.primary()
        if youtube_opened(screen):
            return {'status': WORKING, 'observed': clip}
    raise WorkflowError(f'YouTube did not open the search: {screen.texts()[:20]}')


def youtube_opened(screen):
    """Android gives the address to the YouTube app when it is installed."""
    limit = time.monotonic() + 60
    while time.monotonic() < limit:
        try:
            nodes = screen.nodes()
        except WorkflowError:
            # Playing previews keep the results moving. The app's search field opens a still page with the same words.
            check('com.google.android.youtube' in screen.shell('dumpsys window | grep mCurrentFocus'), 'another app keeps moving')
            scale = int(screen.shell('wm density').split()[-1]) / 160
            screen.shell(f'input tap {int(100 * scale)} {int(48 * scale)}')
            time.sleep(2)
            continue
        answer(screen, nodes, 'Don’t allow')  # Its question about notifications covers the page.
        if any(node.get('package') == 'com.google.android.youtube' and node.get('text') == 'tokyo tower' or
               'youtube.com/results?search_query=tokyo' in node.get('text', '') for node in nodes):
            return True
        time.sleep(1)
    return False


@case('tailwindcss', 'search-classes', 'Search “mt-4”: the class .mt-4 is listed with margin-top: 1rem; find .line-clamp-3 and copy its CSS')
def tailwind_classes(screen, extension, command, name):
    start(screen, extension, command)
    screen.wait('extension-row-0', 60)
    screen.enter('extension-search', 'mt-4')
    screen.wait('.-mt-4', 30)
    scroll_to(screen, 'margin-top: 1rem;')  # Negative margins come first. On a phone this is the row's second line.
    check(screen.find('.mt-4'), f'another class has this margin: {screen.texts()}')
    screen.shot(name)
    screen.enter('extension-search', 'line-clamp-3')
    screen.wait('.line-clamp-3', 30)
    clip = copied(screen, 'Copy CSS')
    check('-webkit-line-clamp: 3;' in clip and 'overflow: hidden;' in clip, f'unexpected: {clip!r}')
    return {'status': WORKING, 'observed': clip}


@case('emoji', 'emoji', 'Search “snowman”, copy the first emoji; open the command again: it is listed as recently used')
def emoji(screen, extension, command, name):
    start(screen, extension, command)
    screen.wait('extension-row-0', 60)
    screen.enter('extension-search', 'snowman')
    wait_text(screen, 'Snowman', 30)
    screen.shot(name)
    clip = copied(screen, 'Copy to Clipboard')
    check(clip[0] in '\u2603\u26c4', f'unexpected: {clip!r}')
    start(screen, extension, command)
    screen.wait('Recently Used', 60)
    wait_text(screen, 'Snowman')
    return {'status': WORKING, 'observed': f'Copied {clip}; listed under Recently Used after the app was opened again'}


@case('perplexity', 'ask-perplexity', 'Submit the empty form: it asks for a question. Type one and submit: the browser opens Perplexity with it')
def perplexity(screen, extension, command, name):
    start(screen, extension, command, {})
    screen.wait('extension-field-query')
    screen.primary()
    screen.wait('Query cannot be empty')
    screen.enter('extension-field-query', 'How tall is Tokyo Tower?')
    screen.shot(name)
    screen.primary()
    address(screen, 'perplexity.ai/')
    return {'status': WORKING, 'observed': 'The browser opened Perplexity'}


@case('google-maps-search', 'quickSearchMaps', 'Set a home address (Tokyo Station), search “Tokyo Tower”: the browser or Maps opens that search')
def google_maps(screen, extension, command, name):
    start(screen, extension, command, {'query': 'Tokyo Tower'}, {'homeAddress': 'Tokyo Station'})
    limit = time.monotonic() + 40
    while time.monotonic() < limit:
        texts = ' '.join(screen.texts())
        if not screen.find('extension-back') and 'Tokyo Tower' in texts.replace('+', ' ').replace('%20', ' '):
            screen.shot(name)
            return {'status': WORKING, 'observed': 'The map opened on Tokyo Tower'}
        answer(screen, screen.nodes(), 'Use without an account', 'No thanks', 'SKIP', 'Skip')
        time.sleep(1)
    raise WorkflowError(f'no map: {screen.texts()[:20]}')


@case('easydict', 'easydict', 'Refuse to share the app list. Type “hello” with the default languages: a Chinese translation is listed; copy it')
def easydict(screen, extension, command, name):
    start(screen, extension, command)
    screen.tap('Don’t share', 40)  # Droidcast's own question about the list of apps on the device.
    screen.enter('extension-search', 'hello')
    screen.wait(lambda node: '你好' in node.get('text', ''), 60)
    screen.shot(name)
    screen.tap(lambda node: '你好' in node.get('text', ''))
    screen.tap('extension-actions')
    screen.wait('inline-menu-search')
    title = next((text for text in screen.texts() if text.startswith('Copy')), None)
    check(title, f'no copy action: {screen.texts()}')
    screen.tap(title)
    clip = screen.clipboard()
    check('你好' in clip, f'unexpected: {clip!r}')
    return {'status': WORKING, 'observed': clip}


@case('raycast-explorer', 'explore-snippets', 'Find the snippet “Shrug” and copy it: the text is the one in the public catalog')
def explore_snippets(screen, extension, command, name):
    catalog = json.loads(public('https://ray.so/api/snippets'))
    expected = next(item['text'] for group in catalog for item in group['snippets'] if item['name'] == 'Shrug')
    start(screen, extension, command)
    screen.wait('extension-row-0', 40)
    screen.enter('extension-search', 'Shrug')
    screen.wait('Shrug')
    screen.shot(name)
    clip = copied(screen, 'Copy Snippet Text')
    check(clip == expected, f'expected {expected!r}, got {clip!r}')
    return {'status': WORKING, 'observed': clip}


@case('myip', 'index', 'Open: the public address is the one another service reports; copy it. The address itself is not recorded')
def my_ip(screen, extension, command, name):
    expected = public('https://api.ipify.org').decode().strip()
    start(screen, extension, command)
    screen.wait(lambda node: expected in node.get('text', ''), 40)
    clip = copied(screen, 'Copy Public IP')
    check(expected in clip, 'the copied address is another one')
    return {'status': WORKING, 'observed': 'The shown and copied address match'}


def read_qr(png):
    """macOS reads the code from the picture of the screen, so the extension is not asked whether it worked."""
    check(sys.platform == 'darwin', 'reading the code back needs macOS')
    program = '''import CoreImage; import Foundation
let image = CIImage(contentsOf: URL(fileURLWithPath: CommandLine.arguments[1]))!
let detector = CIDetector(ofType: CIDetectorTypeQRCode, context: nil, options: [CIDetectorAccuracy: CIDetectorAccuracyHigh])!
for case let code as CIQRCodeFeature in detector.features(in: image) { print(code.messageString ?? "") }
'''
    with tempfile.TemporaryDirectory() as folder:
        path = f'{folder}/read.swift'
        with open(path, 'w') as file:
            file.write(program)
        return subprocess.run(['swift', path, str(png)], capture_output=True, text=True, timeout=120).stdout.split()


@case('qrcode-generator', 'index', 'Type an address, choose PNG with a background, generate and show: the code on the screen reads back as that address')
def qr_code(screen, extension, command, name):
    value = 'https://example.com/droidcast?batch=3'
    start(screen, extension, command)
    screen.enter('extension-field-url', value)
    choose(screen, 'extension-choice-format', 'PNG (w/BG)')
    screen.primary()
    screen.wait('extension-detail', 30)
    screen.wait('extension-detail-image-content', 30)
    codes = read_qr(screen.output / screen.shot(name))
    check(codes == [value], f'the code reads {codes}')
    return {'status': WORKING, 'observed': value}


def choose(screen, field, title):
    screen.reveal(field)
    screen.tap(field)
    if screen.find('inline-menu-search'):
        screen.tap('inline-menu-search')
        screen.type(title)
    screen.tap(lambda node: node.get('text') == title and 'search' not in node.get('resource-id', ''))


@case('ray-so', 'create-a-snippet', 'Type a line of code, choose Python, submit: ray.so opens with exactly that code')
def ray_so(screen, extension, command, name):
    code = 'print("Tokyo", 2 + 2)'
    start(screen, extension, command)
    screen.enter('extension-field-snippet', code)
    choose(screen, 'extension-choice-language', 'Python')
    screen.shot(name)
    screen.primary()
    shown = address(screen, 'ray.so/')
    fragment = dict(urllib.parse.parse_qsl(shown.partition('#')[2].replace('+', '%2B')))
    check(base64.b64decode(fragment.get('code', '') + '==').decode() == code and fragment.get('language') == 'python', f'unexpected: {shown}')
    return {'status': WORKING, 'observed': 'ray.so opened with the typed code and Python'}


@case('random', 'index', 'Find “Uuid”, copy it twice: two different version 4 UUIDs')
def random_data(screen, extension, command, name):
    values = []
    for _ in range(2):
        start(screen, extension, command)
        screen.wait('extension-row-0', 60)
        screen.enter('extension-search', 'uuid')
        screen.wait('Uuid', 30)
        screen.shot(name)
        values.append(copied(screen, 'Copy to Clipboard'))
    check(all(str(uuid.UUID(value)) == value and uuid.UUID(value).version == 4 for value in values) and len(set(values)) == 2, f'unexpected: {values}')
    return {'status': WORKING, 'observed': 'Two different version 4 UUIDs'}


@case('cheatsheets', 'show-cheatsheets', 'Find the “bash” sheet and open it: its headings and code come from the public sheet')
def cheatsheets(screen, extension, command, name):
    source = public('https://raw.githubusercontent.com/rstacruz/cheatsheets/master/bash.md').decode()
    start(screen, extension, command)
    screen.wait('extension-row-0', 40)
    screen.enter('extension-search', 'bash')
    sheet = lambda node: node.get('text') == 'bash' and not node.get('resource-id')
    screen.wait('bash-arrays', 20)
    scroll_to(screen, sheet)  # Sheets such as bash-array-loop come first.
    screen.tap(sheet)
    if not screen.find('extension-detail'):
        screen.primary()
    screen.wait('extension-detail', 40)
    screen.wait('Bash', 30)
    wait_text(screen, 'Getting started')
    line = 'echo "Hello $name!"'
    check(line in source, 'the public sheet changed')
    screen.shot(name)
    for _ in range(6):
        if any(line in text for text in screen.texts()):
            return {'status': WORKING, 'observed': 'Headings and code of the bash sheet'}
        scroll(screen, 'extension-detail')
    raise WorkflowError(f'the example is not shown: {screen.texts()}')


@case('curl', 'index', 'Request a public JSON address: status 200 and the same JSON as a separate request; copy the response')
def curl(screen, extension, command, name):
    url = 'https://jsonplaceholder.typicode.com/todos/1'
    start(screen, extension, command)
    screen.enter('extension-field-url', url)
    screen.primary()
    screen.wait('extension-detail', 40)
    wait_text(screen, 'delectus aut autem', 30)
    screen.shot(name)
    clip = copied(screen, 'Copy Response')
    check(json.loads(clip) == json.loads(public(url)), f'unexpected: {clip!r}')
    return {'status': WORKING, 'observed': 'The copied JSON is the one the address serves'}


@case('google-fonts', 'search-fonts', 'Search “Noto Serif JP”: the family is shown; copy its link tag: the address serves that font')
def google_fonts(screen, extension, command, name):
    start(screen, extension, command)
    screen.wait('extension-grid-cell-0', 90)
    screen.enter('extension-search', 'Noto Serif JP')
    screen.wait('Noto Serif JP', 30)
    time.sleep(6)
    screen.shot(name)
    pictures = 'Image unavailable' not in screen.texts()
    clip = copied(screen, 'Copy Link Tag')
    url = re.search(r'href="(https://fonts\.googleapis\.com/css2[^"]+)"', clip)
    check(url and "font-family: 'Noto Serif JP'" in public(url[1].replace('&amp;', '&')).decode(), f'unexpected: {clip!r}')
    check(pictures, 'the preview is unavailable')
    return {'status': WORKING, 'observed': 'The address in the copied tag serves Noto Serif JP'}


@case('ip-geolocation', 'query-ip-geolocation', 'Look up 8.8.8.8, a public DNS server: Google in the United States; copy everything as JSON')
def ip_geolocation(screen, extension, command, name):
    start(screen, extension, command, {'ipAddress': '8.8.8.8'})
    screen.wait(lambda node: 'Google' in node.get('text', '') or node.get('text') == 'Geolocation Service Unavailable', 40)
    screen.shot(name)
    if screen.find('Geolocation Service Unavailable'):
        return {'status': FAILED, 'observed': 'The command says “Geolocation Service Unavailable”: its service is http://ip-api.com without encryption, and Droidcast allows only HTTPS'}
    clip = copied(screen, 'Copy All Info')
    data = json.loads(clip)
    check(data['IP'] == '8.8.8.8' and data['Location'].startswith('United States') and data['AS'] == 'AS15169', f'unexpected: {clip!r}')
    return {'status': WORKING, 'observed': f'{data["AS"]}, {data["ISP"]}'}


@case('iconify', 'search-icons', 'Search “home”: icons are drawn; copy one by name and as SVG: the picture is the one the public service has under that name')
def iconify(screen, extension, command, name):
    start(screen, extension, command)
    screen.enter('extension-search', 'home')
    screen.wait('extension-grid-cell-3', 60)
    time.sleep(3)
    screen.shot(name)
    missing = 0
    for _ in range(4):
        missing = max(missing, screen.texts().count('Image unavailable'))
        scroll(screen, 'extension-grid')
    svg = copied(screen, 'Copy SVG String')
    start(screen, extension, command)
    screen.enter('extension-search', 'home')
    screen.wait('extension-grid-cell-3', 60)
    label = copied(screen, 'Copy Name')
    check(re.fullmatch('[a-z0-9-]+:[a-z0-9-]+', label), f'unexpected: {label!r}')
    shapes = lambda text: [sorted(node.attrib.items()) for node in ElementTree.fromstring(text).iter() if node.tag.endswith('path')]
    expected = shapes(public(f'https://api.iconify.design/{label.replace(":", "/")}.svg'))
    check(expected and shapes(svg) == expected, f'{label} is another picture')
    if missing:
        return {'status': PARTIAL, 'observed': f'{label} is right. Animated icons, such as those of Line-MD, say “Image unavailable”'}
    return {'status': WORKING, 'observed': label}


@case('reddit-search', 'index', 'Search “android” without an account: posts are listed; copy the address of the first: it is a Reddit post')
def reddit(screen, extension, command, name):
    start(screen, extension, command)
    screen.enter('extension-search', 'android')
    screen.primary()
    refusal = lambda node: re.match('Reddit (responded with|blocked|is rate limiting)', node.get('text', ''))
    screen.wait(lambda node: screen.matches(node, 'extension-row-1') or refusal(node), 60)
    screen.shot(name)
    answer = screen.find(refusal)
    if answer:
        return {'status': FAILED, 'observed': f'The command says “{answer["text"]}”'}
    clip = copied(screen, 'Copy Post URL')
    check(re.match(r'https://(www\.)?reddit\.com/r/\w+/comments/', clip), f'unexpected: {clip!r}')
    return {'status': WORKING, 'observed': 'The copied address is a Reddit post'}


@case('raycast-timezone-converter', 'index', 'Choose a sort order. Add Asia/Tokyo and America/New York: both show the time computed separately; open the command again: they are kept')
def timezones(screen, extension, command, name):
    start(screen, extension, command, choices={'sortTimezones': 'Sort Alphabetically'})
    zones = {'Asia/Tokyo': 'Asia - Tokyo', 'America/New_York': 'America - New York'}
    for title in zones.values():
        screen.tap('extension-actions')
        screen.tap('Add Timezones…')
        screen.tap('inline-menu-search')
        screen.type(title.split(' - ')[1])
        screen.tap(lambda node: node.get('text', '').startswith(title + ' ('))
        if screen.find('inline-menu-search'):
            screen.keys('BACK')
    for attempt in ('added', 'kept'):
        if attempt == 'kept':
            start(screen, extension, command)
        wait_text(screen, 'Local time', 30)
        moment = datetime.datetime.fromtimestamp(device_ms(screen) / 1000, datetime.timezone.utc)
        shown = []
        for _ in range(4):  # On a phone the added zones are below the map.
            texts = [text.replace('\u202f', ' ') for text in screen.texts()]
            shown += zip(texts, texts[1:])
            if all(any(label.startswith(title + ' (') and value.endswith('M') for label, value in shown) for title in zones.values()):
                break
            scroll(screen, 'extension-detail')
        for zone, title in zones.items():
            local = moment.astimezone(zoneinfo.ZoneInfo(zone))
            # The clock is read when the command starts, so the minute before is right too.
            times = [f'{value:%b} {value.day}, {value.year}, {value:%I:%M %p}'.replace(', 0', ', ') for value in (local, local - datetime.timedelta(minutes=1), local - datetime.timedelta(minutes=2))]
            check(any(label.startswith(title + ' (') and value in times for label, value in shown), f'{title} is not {times[0]}: {shown}')
        screen.shot(name)
    return {'status': WORKING, 'observed': 'Both times are right and kept after the app was stopped'}
