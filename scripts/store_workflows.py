#!/usr/bin/env python3
"""Run named Raycast Store commands in the real app and check what they produce.

Everything goes through the screen: the extension is installed from Raycast
Store, the command is found by search, arguments are typed, buttons are tapped.
The clipboard is read by pasting into a separate test app. Bundles are never
executed on the host. A recorded pass covers only the workflow in its record.
"""
from pathlib import Path
import argparse
import hashlib
import json
import re
import shlex
import subprocess
import time
import zipfile
from xml.etree import ElementTree

from extension_bundle_snapshot import skipped_on_install

APP = 'dev.tinycast.android'
PASTE_SERVICE = APP + '/' + APP + '.MenuSearchService'
CALLER = APP + '.test/dev.tinycast.android.ReviewedTextCallerActivity'
SEARCH = 'Search for apps and commands…'
STATUSES = {'tested-working-for-listed-workflow', 'tested-partial', 'observed-failed',
            'platform-unsupported-with-specific-reason', 'requires-user-configuration/authentication'}
WORKING, PARTIAL, FAILED, UNSUPPORTED, NEEDS_SETUP = (
    'tested-working-for-listed-workflow', 'tested-partial', 'observed-failed',
    'platform-unsupported-with-specific-reason', 'requires-user-configuration/authentication')


class WorkflowError(Exception):
    """The screen did not reach the state a step needs."""


def check(condition, message):
    # Explicit, so that python -O cannot remove an expectation.
    if not condition:
        raise WorkflowError(message)


class Screen:
    def __init__(self, adb, serial, output):
        self.command = [adb, '-s', serial]
        self.output = output
        self.slow = set()  # Fields that lost or mixed up quick typing.

    def adb(self, *values):
        return subprocess.run(self.command + list(values), capture_output=True, timeout=90).stdout

    def shell(self, value):
        return self.adb('shell', value).decode(errors='replace')

    def nodes(self):
        for _ in range(5):
            # A screen that keeps moving gives no new dump, and the last one shows an earlier screen.
            self.shell('rm -f /sdcard/ui.xml; uiautomator dump /sdcard/ui.xml >/dev/null 2>&1')
            value = self.adb('exec-out', 'cat', '/sdcard/ui.xml').decode(errors='replace')
            if '</hierarchy>' in value:
                # The device writes an attribute that contains " in single quotes.
                return [node.attrib for node in ElementTree.fromstring(value).iter('node')]
            time.sleep(.5)
        raise WorkflowError('no screen hierarchy')

    @staticmethod
    def matches(node, selector):
        return (node.get('resource-id', '').split('/')[-1] == selector or node.get('text') == selector
                or node.get('content-desc') == selector)

    def find(self, selector, nodes=None):
        test = selector if callable(selector) else lambda node: self.matches(node, selector)
        return next((node for node in (nodes or self.nodes()) if test(node)), None)

    def wait(self, selector, seconds=20):
        limit = time.monotonic() + seconds
        while True:
            node = self.find(selector)
            if node:
                return node
            if time.monotonic() > limit:
                raise WorkflowError(f'did not appear: {selector if isinstance(selector, str) else "expected state"}')
            time.sleep(.3)

    @staticmethod
    def center(node):
        left, top, right, bottom = map(int, re.findall(r'\d+', node['bounds']))
        return (left + right) // 2, (top + bottom) // 2

    def tap(self, selector, seconds=20):
        x, y = self.center(self.wait(selector, seconds))
        self.shell(f'input tap {x} {y}')
        time.sleep(.7)

    def reveal(self, selector):
        """Scroll a form or the Store list until nothing covers the node. A swipe outside them closes the palette."""
        for attempt in range(16):
            nodes = self.nodes()
            node = self.find(selector, nodes)
            form = next(filter(None, (self.find(tag, nodes) for tag in ('extension-configuration', 'extension-form', 'store-results'))), None)
            if not form:
                return
            left, top, right, bottom = map(int, re.findall(r'\d+', form['bounds']))
            if node:
                field = list(map(int, re.findall(r'\d+', node['bounds'])))
                # A control needs its touch height; one line of text is lower.
                if field[3] - field[1] >= (48 if node.get('resource-id') else 20) and field[3] <= bottom:
                    return
            middle, travel = (left + right) // 2, (bottom - top) // 3
            start, end = bottom - 12, bottom - 12 - travel
            if attempt >= 8:  # Not further down, so look above.
                start, end = end, start
            self.shell(f'input swipe {middle} {start} {middle} {end} 400')
            time.sleep(.7)
        raise WorkflowError(f'could not reach {selector}')

    def keys(self, *codes):
        self.shell('input keyevent ' + ' '.join(codes))
        time.sleep(.5)

    def combo(self, *codes):
        self.shell('input keycombination ' + ' '.join(codes))
        time.sleep(.6)

    def type(self, value, burst=10):
        # A long `input text` can be dropped as stale on a loaded host.
        for number, line in enumerate(value.split('\n')):
            if number:
                self.keys('ENTER')
            for start in range(0, len(line), burst):
                self.shell('input text ' + shlex.quote(line[start:start + burst].replace(' ', '%s')))
                if burst == 1:
                    time.sleep(.3)
        time.sleep(.5)

    def enter(self, selector, value):
        """Type into a field and make sure the characters arrived. Slow typing after a miss is recorded."""
        for attempt in range(4):
            self.reveal(selector)
            self.tap(selector)
            self.combo('CTRL_LEFT', 'A')
            self.keys('DEL')
            self.type(value, 1 if attempt else 10)
            if self.text(selector) == value:
                if attempt:
                    self.slow.add(selector)
                return
        raise WorkflowError(f'{selector} did not keep the typed text')

    def text(self, selector):
        node = self.find(selector)
        check(node, f'missing: {selector}')
        return node.get('text', '')

    def texts(self):
        return [node['text'] for node in self.nodes() if node.get('text')]

    def shot(self, name):
        time.sleep(.6)
        path = self.output / (name + '.png')
        path.write_bytes(self.adb('exec-out', 'screencap', '-p'))
        return path.name

    # A separate app with its own UID stands in for the app a person works in.
    def caller(self, text):
        self.shell(f'am start -W -n {CALLER} --es source {shlex.quote(text)}')
        time.sleep(1)
        self.wait('edit')

    def set_clipboard(self, text):
        self.caller(text)
        self.tap('edit')
        self.combo('CTRL_LEFT', 'A')
        self.combo('CTRL_LEFT', 'C')

    def clipboard(self):
        self.caller('')
        self.tap('edit')
        self.combo('CTRL_LEFT', 'V')
        return self.text('edit')

    def open(self):
        self.shell(f'am force-stop {APP}; input keyevent HOME; am start -W -a android.settings.SETTINGS')
        time.sleep(1)
        self.shell(f'am start -W -n {APP}/.MainActivity')
        self.wait(SEARCH)
        time.sleep(.8)

    @staticmethod
    def result(title, subtitle):
        """Matches the search result that is announced with this title and subtitle."""
        return lambda node: (node.get('content-desc', '') + '.').startswith(f'{title}. {subtitle}.')

    def open_command(self, extension, command):
        self.open()
        row = self.result(command['title'], extension['title'])
        for _ in range(3):
            self.combo('CTRL_LEFT', 'L')
            self.combo('CTRL_LEFT', 'A')
            self.keys('DEL')
            self.type(command['title'])
            for _ in range(6):
                if self.find(row):
                    self.tap(row)
                    return
                time.sleep(.5)
        raise WorkflowError(f'search did not list {command["title"]} from {extension["title"]}')

    def run_with(self, arguments):
        for name, value in arguments.items():
            self.enter('argument-' + name, value)
        self.tap('run-extension-setup')

    def run_selected(self, extension, command, text, paste=False):
        """Select text in the other app, review it, choose the command and press Run."""
        self.shell(f'am force-stop {APP}')
        self.caller(text)
        if paste:
            # Android selects no field by itself after a touch, so tap it as a person does.
            self.tap('edit')
            self.combo('CTRL_LEFT', 'A')
            self.paste_service()
        self.tap_with_service('button1') if paste else self.tap('button1')
        self.tap('text-input-choose')
        self.tap('inline-menu-search')
        self.type(command['title'])
        self.tap(f'{extension["title"]} · {command["title"]}')
        self.tap_with_service('text-input-run') if paste else self.tap('text-input-run')

    # Reading the screen with uiautomator switches every accessibility service off while it runs, so a step that
    # needs Droidcast's own service waits until Android has started it again, and nothing reads the screen right after.
    def tap_with_service(self, selector):
        x, y = self.center(self.wait(selector))
        time.sleep(4)
        self.shell(f'input tap {x} {y}')
        time.sleep(3)

    def paste_service(self):
        """Stopping the app also takes its service out of Android's Accessibility settings."""
        self.shell(f'settings put secure enabled_accessibility_services {PASTE_SERVICE}; settings put secure accessibility_enabled 1')
        time.sleep(4)

    def allow_paste(self):
        """Turn on Settings, General, Paste into apps, once."""
        if getattr(self, 'paste_ready', False):
            return
        self.open()
        self.combo('CTRL_LEFT', 'L')
        self.type('Droidcast preferences')
        self.tap(self.result('Droidcast preferences', 'Global shortcut, privacy & app information'))
        time.sleep(2)
        width, height = map(int, re.findall(r'(\d+)x(\d+)', self.shell('wm size').splitlines()[-1])[0])
        def scroll_to(tag):
            for _ in range(12):
                if self.find(tag):
                    return True
                self.shell(f'input swipe {width * 6 // 10} {height * 7 // 10} {width * 6 // 10} {height * 4 // 10} 400')
                time.sleep(.7)
        scroll_to('settings-paste')
        self.tap('settings-paste')
        check(scroll_to('settings-paste-service'), 'the paste switch did not turn on')
        self.paste_ready = True

    def paste_question(self, extension, text):
        """The question a command has to ask before it pastes by itself. Looking sooner would switch the service off."""
        time.sleep(20)
        title = self.wait(lambda node: node.get('text', '').startswith('Paste into '))['text']
        words = self.texts()
        check(f'{extension["title"]} wants to paste this text:' in words and text in words, f'unexpected question: {words}')
        return title

    def completion(self, seconds=45):
        """The final words of a no-view command, or its error."""
        self.wait(lambda node: node.get('resource-id', '').split('/')[-1] in
                  ('extension-completion-return', 'extension-error', 'extension-paste-title'), seconds)
        nodes = self.nodes()
        for tag in ('extension-error', 'extension-status', 'extension-paste-title'):
            node = self.find(tag, nodes)
            if node:
                return node['text']
        raise WorkflowError('no completion text')

    def primary(self):
        self.tap('extension-primary')

    def action(self, title):
        self.tap('extension-actions')
        self.tap('inline-menu-search')
        self.type(title)
        # The search field shows the typed title too.
        self.tap(lambda node: node.get('text') == title and not node.get('resource-id', '').endswith('inline-menu-search'))

    def install(self, extension):
        self.open()
        self.combo('CTRL_LEFT', 'L')
        self.type('Raycast Store')
        self.tap(self.result('Raycast Store', 'Find, install & manage extensions'))
        # A device keyboard types ASCII, so “Iconify — Search Icons” is found by its first word.
        self.enter('store-search', re.split('[^ -~]', extension['title'])[0].strip())
        # The previous list stays until the answer arrives. Scrolling that one would pass the match.
        try:
            self.wait('install-' + extension['store_name'], 30)
        except WorkflowError:
            pass
        self.reveal('install-' + extension['store_name'])
        self.tap('install-' + extension['store_name'])
        self.tap('confirm-install')
        self.wait('uninstall-' + extension['store_name'], 120)

    def installed_files(self, extension):
        root = f'files/extensions/{extension["store_id"]}'
        listing = self.shell(f'run-as {APP} sh -c {shlex.quote(f"cd {root} && find . -type f -exec sha256sum {{}} +")}')
        files = {}
        for line in listing.splitlines():
            digest, _, path = line.partition('  ')
            files[path.removeprefix('./')] = digest
        files.pop('.tinycast-store.json', None)
        return files


def archive_files(path, manifest_path):
    prefix = manifest_path.removesuffix('package.json')
    with zipfile.ZipFile(path) as archive:
        return {entry.filename.removeprefix(prefix): hashlib.sha256(archive.read(entry)).hexdigest()
                for entry in archive.infolist() if not entry.is_dir() and not skipped_on_install(entry)}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--adb', required=True)
    parser.add_argument('--serial', required=True)
    parser.add_argument('--bundles', required=True, type=Path, help='output folder of extension_bundle_snapshot.py')
    parser.add_argument('--output', required=True, type=Path)
    parser.add_argument('--only', help='comma-separated extension or extension/command names')
    args = parser.parse_args()
    from store_workflow_cases import CASES
    import store_workflow_cases_003  # Adds its workflows to CASES.
    args.output.mkdir(parents=True, exist_ok=True)
    snapshot = json.loads((args.bundles / 'snapshot.json').read_text())
    extensions = {item['store_name']: item for item in snapshot['extensions'] if item['state'] == 'frozen'}
    only = set(args.only.split(',')) if args.only else None
    chosen = [case for case in CASES if case.extension in extensions and
              (not only or case.extension in only or f'{case.extension}/{case.command}' in only)]
    screen = Screen(args.adb, args.serial, args.output)
    apks = {name: screen.shell(f'sha256sum $(pm path {name} | sed s/package://)').split()[0] for name in (APP, APP + '.test')}
    environment = {'api': screen.shell('getprop ro.build.version.sdk').strip(), 'abi': screen.shell('getprop ro.product.cpu.abi').strip(),
                   'webview': (re.findall(r'\(com[^,]*, ([^)]*)\)', screen.shell('dumpsys webviewupdate')) or ['unknown'])[0],
                   'size': screen.shell('wm size').splitlines()[-1].split(': ')[-1], 'density': screen.shell('wm density').splitlines()[-1].split(': ')[-1],
                   'app_sha256': apks[APP], 'test_app_sha256': apks[APP + '.test'], 'date': time.strftime('%Y-%m-%d')}
    results = {'schema_version': 1, 'environment': environment, 'commands': []}
    installed = set()
    for case in chosen:
        extension = extensions[case.extension]
        command = next(item for item in extension['commands'] if item['name'] == case.command)
        record = {'extension': case.extension, 'handle': extension['handle'], 'command': case.command, 'mode': command['mode'],
                  'archive_sha256': extension['archive_sha256'], 'command_sha256': command['file_sha256'],
                  'store_reported_commit_sha': extension['store_reported_commit_sha'], 'workflow': case.workflow}
        name = f'{case.extension}-{case.command}'
        try:
            if case.extension not in installed:
                screen.install(extension)
                archive = args.bundles / extension['archive_cache_path']
                check(hashlib.sha256(archive.read_bytes()).hexdigest() == extension['archive_sha256'], 'frozen archive changed')
                check(screen.installed_files(extension) == archive_files(archive, extension['manifest_path']),
                      'the Store installed different files from the frozen archive')
                installed.add(case.extension)
            screen.slow.clear()
            record.update(case.run(screen, extension, command, name))
            check(record['status'] in STATUSES, 'unknown status')
        except (WorkflowError, subprocess.TimeoutExpired) as error:
            # Needs a person to look: a driver timeout alone does not blame the app or the extension.
            record.update(status='needs-triage', observed=str(error))
            try:
                record['screen'] = screen.texts()[:40]
            except WorkflowError:
                pass
        if screen.slow:
            record['quick_typing_failed_in'] = sorted(screen.slow)
        if record['status'] == 'needs-triage' or not (args.output / (name + '.png')).exists():
            screen.shot(name)
        record['capture'] = name + '.png'
        results['commands'].append(record)
        (args.output / 'results.json').write_text(json.dumps(results, indent=2, ensure_ascii=False) + '\n')
        print(record['status'], name, '|', record.get('observed', '')[:300], flush=True)
    return 0 if all(item['status'] in STATUSES for item in results['commands']) else 1


if __name__ == '__main__':
    # Through the import, so that the cases raise the same WorkflowError this module catches.
    from store_workflows import main as run
    raise SystemExit(run())
