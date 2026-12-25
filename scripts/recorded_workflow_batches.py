"""The recorded-tests rows of the later batches, built from their published validation data.

Used by verify-recorded-workflow-catalog.py. A payload's file list is only accepted when it
gives the inventory digest that the batch snapshot already holds.
"""
from pathlib import Path
import hashlib
import json
import re
import struct
import sys
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
from extension_bundle_snapshot import skipped_on_install

COMPAT = 'docs/validation/extension-compatibility/'
OFFLINE, CONTEXT, HANDOFF, FETCH = (
    '0a4cbded', '729f22b5', 'ac08c700', 'a1381c9f')
# Commit that holds the results, and the batch number.
BATCHES = [('99ad31b1', '002'), ('08db4cec', '003')]
PROFILES = ['Tablet 100%: 1920×1200 / 240 dpi', 'Phone 100%: 1080×2340 / 420 dpi']
WEBVIEW = 'com.google.android.webview'
LIMITS = ['Only this listed workflow was checked. Other arguments/actions and your current app/device remain unverified.']
OUTCOMES = {'tested-working-for-listed-workflow': 'worked_for_workflow', 'tested-partial': 'partial',
            'observed-failed': 'observed_failure', 'platform-unsupported-with-specific-reason': 'entry_unavailable',
            'requires-user-configuration/authentication': 'configuration_required'}
STEPS = ['startup', 'interaction', 'destination']


def require(condition, message):
    if not condition:
        raise ValueError(message)


def encode(catalog):
    """Indented JSON with one line for each file, so that a new extension stays readable in a diff."""
    text = json.dumps(catalog, indent=2, ensure_ascii=False)
    return (re.sub(r'\{\s+("path": .*,)\s+("size": \d+,)\s+("sha256": "\w+")\s+\}', r'{\1 \2 \3}', text) + '\n').encode()


def payload_sha256(files):
    """The framing of ExtensionPayloadIdentity.kt."""
    digest = hashlib.sha256(b'droidcast-extension-payload-v1\0')
    for item in sorted(files, key=lambda file: file['path'].encode()):
        path = item['path'].encode()
        digest.update(struct.pack('>I', len(path)) + path + struct.pack('>Q', item['size']) + bytes.fromhex(item['sha256']))
    return digest.hexdigest()


def archive_files(path, prefix):
    with zipfile.ZipFile(path) as archive:
        rows = [(entry.filename, archive.read(entry)) for entry in archive.infolist()
                if not entry.is_dir() and not skipped_on_install(entry)]
    return [dict(path=name.removeprefix(prefix), size=len(data), sha256=hashlib.sha256(data).hexdigest())
            for name, data in sorted(rows, key=lambda row: row[0].encode())]


def snapshot_row(source, files):
    prefix = source['manifest_path'].removesuffix('package.json')
    inventory = sorted((dict(path=prefix + file['path'], bytes=file['size'], sha256=file['sha256']) for file in files), key=lambda file: file['path'])
    digest = hashlib.sha256(json.dumps(inventory, sort_keys=True, separators=(',', ':')).encode()).hexdigest()
    require(digest == source['file_inventory_sha256'], f'The file list of {source["store_name"]} is not the recorded one')
    return dict(archive_sha256=source['archive_sha256'], handle=source['handle'], name=source['store_name'],
                package_name=source['package_name'], manifest_sha256=source['manifest_sha256'], payload_sha256=payload_sha256(files), files=files,
                commands=[dict(name=item['name'], mode=item['mode'], sha256=item['file_sha256'], title=item['title']) for item in source['commands']])


def batch_phases(phases, status, failed_phase, observed):
    detail = dict(setup=('passed', 'Installed from Raycast Store inside the app. The installed files matched the frozen archive.'),
                  startup=('passed', 'Found by search in the app and started.'),
                  interaction=('passed', 'Every step of the listed workflow ran through the screen.'),
                  destination=('passed', observed),
                  persistence=('not_exercised', 'Checked only if the listed workflow opens the command again.'),
                  lifecycle=('not_exercised', 'Return to the previous app was checked only if the listed workflow says so.'))
    if status != 'tested-working-for-listed-workflow':
        result = 'failed' if status in ('observed-failed', 'tested-partial') else 'blocked'
        failed_phase = 'startup' if status == 'platform-unsupported-with-specific-reason' else failed_phase or 'destination'
        detail[failed_phase] = (result, observed)
        for step in STEPS[STEPS.index(failed_phase) + 1:]:
            detail[step] = ('not_exercised', 'Not reached.')
    return phases(**detail)


def add_batch(number, commit, revision, read, snapshots, by_name, add, phases, file_lists):
    commit = revision(commit)
    source = read(commit, f'{COMPAT}batch-{number}-snapshot.json')
    results_path = f'{COMPAT}batch-{number}-results.json'
    results = read(commit, results_path)
    added = {}
    for item in source['extensions']:
        require(item['state'] == 'frozen', 'A batch extension is not frozen')
        row = snapshot_row(item, file_lists(number, item))
        snapshots.append(row)
        added[item['store_name']] = row
    by_name.update(added)
    tablet, phone = results['runs']['tablet'], results['runs']['phone']
    same = lambda key: tablet[key] == phone[key]
    require(all(map(same, ('app_sha256', 'test_app_sha256', 'webview', 'api', 'app_build_commit'))), 'The two runs used different builds')
    environment = dict(app_source=revision(tablet['app_build_commit']), app_sha256=tablet['app_sha256'],
                       test_source=revision(tablet['app_build_commit']), test_sha256=tablet['test_app_sha256'], android_api=int(tablet['api']),
                       device='Android emulator, ' + tablet['abi'], webview_package=WEBVIEW, webview_version=tablet['webview'], profiles=PROFILES)
    severity = list(OUTCOMES)
    for item in results['commands']:
        require(item['archive_sha256'] == added[item['extension']]['archive_sha256'], 'A result belongs to another archive')
        both = [item['results'][layout] for layout in ('tablet', 'phone')]
        worst = max(both, key=lambda one: severity.index(one['status']))
        texts = [one['observed'] for one in both]
        observed = texts[0] if texts[0] == texts[1] else f'Tablet: {texts[0]}. Phone: {texts[1]}.'
        add(item['extension'], item['command'], f'batch{number}-{item["extension"]}-{item["command"]}'.lower().replace('_', '-'),
            OUTCOMES[worst['status']], item['workflow'] + '.', 'Set in the app as the workflow says. Everything else keeps its default.', LIMITS,
            batch_phases(phases, worst['status'], worst.get('failed_phase'), observed), environment, commit, results_path,
            'docs/EXTENSION-WORKFLOWS.md', kind='entry_probe' if OUTCOMES[worst['status']] == 'entry_unavailable' else 'execution')


def add_earlier(revision, read, by_name, add, phases):
    """Commands of the batch 001 archives that later runs exercised."""
    offline, context, handoff, fetch = map(revision, (OFFLINE, CONTEXT, HANDOFF, FETCH))

    def environment(identity, record, webview=None):
        hashes = identity['apk_hashes']
        require(record['installed_build_commit'] == identity['runtime_source_commit'], 'The record belongs to another app build')
        return dict(app_source=identity['runtime_source_commit'], app_sha256=hashes['app-debug.apk'], test_source=identity['test_source_commit'],
                    test_sha256=hashes['app-debug-androidTest.apk'], android_api=36, device='Tinycast_Tablet_API_36',
                    webview_package=None, webview_version=None, profiles=PROFILES)

    def pair(commit, base, cohorts, case, identity, command, extension, digest_key, outcome=None):
        """Both layouts must hold the same passed record of this exact command file."""
        hashes = {item['name']: item['sha256'] for item in by_name[extension]['commands']}
        for cohort in cohorts:
            runner = read(commit, f'{base}/cohorts/{cohort}/runner-record.json')
            require((runner['apk_sha256'], runner['test_apk_sha256']) == tuple(identity['apk_hashes'][name] for name in ('app-debug.apk', 'app-debug-androidTest.apk')),
                    'The run used another build')
            record = read(commit, f'{base}/cohorts/{cohort}/{case}')
            require(record['passed'] and record[digest_key] == hashes[command] and record.get('workflow_outcome') == outcome, f'{command} has another record')
        return record

    base = 'docs/validation/offline-workflows'
    identity = read(offline, base + '/identities/build-harness-v7.json')
    forms = ['final-offline-form-phone-phone100-v8', 'final-offline-form-tablet-tablet100-v8']
    copied = 'The clipboard contained the expected value.'
    note = 'Preferences and text were set by the test. Typing on a keyboard was not checked.'
    for extension, command, case, cohorts, workflow in [
        ('uuid-generator', 'generateV7', 'uuidv7generatesthreefreshidsandownedhistory', [forms[0], 'control-uuid-v7-new-tablet100-v8'], 'Ask for three version 7 UUIDs: three different values with the right version, variant and time.'),
        ('uuid-generator', 'generateUlid', 'uuidulidshaveboundedtimestampsmonotonicorderandownedhistory', forms, 'Ask for three ULIDs: three different, increasing values with the right time.'),
        ('uuid-generator', 'generateTypeID', 'uuidtypeidshaveownedprefixesandversionsevensuffixes', forms, 'Ask for three TypeIDs with a prefix: each suffix decodes to a version 7 UUID.'),
        ('uuid-generator', 'parseTypeID', 'uuidparsestheindependenttypeidvector', forms, 'Parse one known TypeID: the UUID it stands for is copied.'),
        ('uuid-generator', 'formatUuid', 'uuidformatstheindependentcanonicalvector', forms, 'Format one UUID without hyphens: its usual form is copied.'),
        ('uuid-generator', 'packTypeID', 'uuidpackstheindependenttypeidvector', forms, 'Pack a prefix and one known UUID: the expected TypeID is copied.'),
        ('lorem-ipsum', 'paragraphs', 'loremproducesexactlytwoboundedparagraphs', forms, 'Ask for two paragraphs: exactly two are copied.'),
        ('lorem-ipsum', 'sentences', 'loremproducesexactlythreeboundedsentences', forms, 'Ask for three sentences: exactly three are copied.'),
        ('json-format', 'formatJsonLines', 'jsonlinesrejectsinvalidinputthencopiesexactunicodelines', forms, 'Invalid JSON shows an error. A valid list opens as JSON Lines and is copied exactly.'),
        ('json-format', 'formatToJsonValue', 'jsonvalueescapesunicodeandreloadsitsownedinput', forms, 'Escape text with quotes, Japanese, an emoji, a line break and a tab: the exact JSON string is copied.'),
    ]:
        path = f'cases/form-frozen{case}-record.json'
        record = pair(offline, base, cohorts, path, identity, command, extension, 'command_sha256')
        add(extension, command, f'offline-{extension}-{command.lower()}', 'worked_for_workflow', workflow, note, LIMITS, phases(destination=('passed', copied)),
            environment(identity, record), offline, f'{base}/cohorts/{cohorts[-1]}/{path}', 'docs/OFFLINE-COMMANDS-AND-RETURN.md')
    for command, cohorts, workflow in [
        ('formatSelection', ['control-json-selection-new-phone100-v8', 'final-json-selection-tablet100-v8'], 'Select JSON in another app, review it and run: the formatted text is copied and the source stays the same.'),
        ('formatSelectionAndShow', ['final-legacy-review-phone100-v8', 'final-legacy-review-tablet100-v8'], 'Select JSON in another app, review it and run: the formatted text is shown, then copied exactly.'),
    ]:
        path = 'cases/text-selectedjsonrunsonlyafterreviewthencopiesandreturns-record.json'
        record = pair(offline, base, cohorts, path, identity, command, 'json-format', 'command_sha256')
        add('json-format', command, f'offline-json-format-{command.lower()}', 'worked_for_workflow', workflow, 'Sample JSON selected in a separate test app.', LIMITS,
            phases(destination=('passed', copied), lifecycle=('passed', 'Return went back to the source app with its text and selection unchanged.')),
            environment(identity, record), offline, f'{base}/cohorts/{cohorts[-1]}/{path}', 'docs/OFFLINE-COMMANDS-AND-RETURN.md')

    checkpoint = read(revision('8fd173baaadaf3e19ecc1cd04e9cb99d1211a141'), COMPAT + 'batch-001-checkpoint.json')
    for run in ('phone', 'tablet-history-focus'):
        row = next(item for item in checkpoint['runs'][run]['workflows'] if item['command'] == 'viewHistory')
        require(row['status'] == 'tested-working-for-listed-workflow' and row['action_output_verified'], 'viewHistory has another record')
    add('uuid-generator', 'viewHistory', 'batch001-uuid-generator-viewhistory', 'worked_for_workflow', 'Generate values, open the history again and copy a saved value.',
        'Sample inputs and configured preferences from the published workflow report.', LIMITS, phases(),
        dict(app_source=checkpoint['host_source_commit'], app_sha256=checkpoint['app_sha256'], test_source=checkpoint['host_source_commit'],
             test_sha256=checkpoint['test_apk_sha256'], android_api=36, device='Tinycast_Tablet_API_36', webview_package=WEBVIEW,
             webview_version='133.0.6943.137', profiles=PROFILES),
        revision('8fd173baaadaf3e19ecc1cd04e9cb99d1211a141'), COMPAT + 'batch-001-checkpoint.json', 'docs/EXTENSION-WORKFLOWS.md')

    quality = LIMITS + ['Translation quality was not checked.']
    returned = ('passed', 'Return went back to the source app with its text and selection unchanged.')
    base = COMPAT + 'fetch'
    for command, name, harness, case, digest_key, workflow, back in [
        ('translate-form', 'frozen-translate', '3', 'detail-frozentranslateformreportsownedinputnetworkandcopyoutcome', 'frozen_command_sha256', 'Translate “hello” from English to Japanese in the form, then copy the result.',
         ('passed', 'Back returned to the search it was opened from.')),
        ('instant-translate-copy', 'frozen-selected-translate', '4', 'text-selectedtranslationrunsonlyafterreviewandreportsexactcopyorservicefailure', 'translation_command_sha256', 'Select “hello” in another app, review it and run: the Japanese result is copied.', returned),
    ]:
        identity = read(fetch, f'{base}/identities/build-harness-v{harness}.json')
        cohorts = [f'{name}-phone-v1', f'{name}-tablet-v1']
        path = f'captures/{case}-record.json'
        record = pair(fetch, base, cohorts, path, identity, command, 'translate', digest_key, 'working-observed-path')
        require(record['copy_exact'], f'{command} has another record')
        add('translate', command, f'fetch-translate-{command}', 'worked_for_workflow', workflow, 'English to Japanese, set by the test.', quality,
            phases(destination=('passed', 'The clipboard contained the translation the service returned.'), lifecycle=back),
            environment(identity, record), fetch, f'{base}/cohorts/{cohorts[-1]}/{path}', 'docs/EXTENSION-FETCH-ROUTING.md')

    path = 'cases/text-selectedtranslationrunsonlyafterreviewandreportsexactcopyorservicefailure-record.json'
    typed = 'Review selected text, change it to “good morning”, wait for the Japanese row and copy it.'
    exact = ('passed', 'The clipboard contained the translation the service returned.')
    base = 'docs/validation/context-workflows'
    identity = read(context, base + '/identities/build-observations-v4.json')
    report = 'docs/CONTEXT-COMMAND-WORKFLOWS.md'
    for command, outcome, status, workflow, changes in [
        ('translate', 'working-observed-path', 'worked_for_workflow', typed, dict(destination=exact)),
        ('quick-translate-view', 'working-observed-path', 'worked_for_workflow', typed, dict(destination=exact)),
        ('instant-translate-view', 'working-display-observed-path', 'worked_for_workflow', 'Select “hello” in another app, review it and run: the Japanese result is shown.',
         dict(destination=('passed', 'The text shown was the translation the service returned. The clipboard did not change.'))),
        ('quick-translate', 'blocked-command-handoff', 'observed_failure', 'Earlier record: the command could not open the command that shows its results.',
         dict(startup=('failed', 'launchCommand is not supported on Android'), interaction=('not_exercised', 'Not reached.'), destination=('not_exercised', 'Not reached.'))),
    ]:
        cohorts = [f'baseline-{command}-{layout}100-v4' for layout in ('phone', 'tablet')]
        record = pair(context, base, cohorts, path, identity, command, 'translate', 'translation_command_sha256', outcome)
        limits = LIMITS + ['This is a retained earlier failure. A separate later record completes the workflow.'] if status == 'observed_failure' else quality
        add('translate', command, f'context-translate-{command}', status, workflow, 'English to Japanese, set by the test.', limits, phases(lifecycle=returned, **changes),
            environment(identity, record), context, f'{base}/cohorts/{cohorts[-1]}/{path}', report)
    cohorts = ['baseline-lorem-ai-phone100-v4', 'baseline-lorem-ai-tablet100-v4']
    denied = 'cases/form-frozenloremaicapabilitydenialkeepsclipboardandreturns-record.json'
    record = pair(context, base, cohorts, denied, identity, 'ai-generate', 'lorem-ipsum', 'command_sha256', 'blocked-ai-capability')
    add('lorem-ipsum', 'ai-generate', 'context-lorem-ipsum-ai-generate', 'observed_failure', 'Run the command. Extensions could not use AI, so it reported that and stopped.', note, LIMITS,
        phases(interaction=('failed', record['frozen_error_text']), destination=('not_exercised', 'No text was generated. The clipboard did not change.')),
        environment(identity, record), context, f'{base}/cohorts/{cohorts[-1]}/{denied}', report)

    base = 'docs/validation/command-handoff'
    app = read(handoff, base + '/identities/build-candidate-v2.json')
    test = read(handoff, base + '/identities/common-v5.json')
    identity = dict(runtime_source_commit=app['runtime_source_commit'], test_source_commit=test['test_source_commit'],
                    apk_hashes={'app-debug.apk': app['apk_hashes']['app-debug.apk'], 'app-debug-androidTest.apk': test['apk_hashes']['app-debug-androidTest.apk']})
    cohorts = ['final-quick-phone100-v3', 'final-quick-tablet100-v3']
    record = pair(handoff, base, cohorts, path, identity, 'quick-translate', 'translate', 'translation_command_sha256', 'working-observed-path')
    require(record['handoff_target'] == 'quick-translate-view' and record['copy_exact'], 'quick-translate has another record')
    add('translate', 'quick-translate', 'handoff-translate-quick-translate', 'worked_for_workflow', 'The command opens the command that shows its results. ' + typed, 'English to Japanese, set by the test.', quality,
        phases(destination=exact, lifecycle=returned), environment(identity, record), handoff, f'{base}/cohorts/{cohorts[-1]}/{path}', 'docs/EXTENSION-COMMAND-HANDOFF.md')


def extend(revision, read, snapshots, by_name, add, phases, asset, archives=None):
    """File lists come from the frozen archives when given, else from the shipped catalog. The recorded digest checks both."""
    shipped = {} if archives else {row['archive_sha256']: row['files'] for row in json.loads(asset.read_text())['snapshots']}

    def file_lists(number, item):
        if not archives:
            require(item['archive_sha256'] in shipped, f'The catalog has no file list for {item["store_name"]}')
            return shipped[item['archive_sha256']]
        path = archives / f'batch-{number}' / item['archive_cache_path']
        require(hashlib.sha256(path.read_bytes()).hexdigest() == item['archive_sha256'], 'A frozen archive changed')
        return archive_files(path, item['manifest_path'].removesuffix('package.json'))

    add_earlier(revision, read, by_name, add, phases)
    for commit, number in BATCHES:
        add_batch(number, commit, revision, read, snapshots, by_name, add, phases, file_lists)
