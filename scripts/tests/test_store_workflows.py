from pathlib import Path
import json
import sys
import tempfile
import unittest
from unittest import mock
import zipfile

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'scripts'))
import store_workflow_cases as cases
import store_workflow_cases_003  # Adds its workflows to CASES.
import store_workflows as driver

EVIDENCE = ROOT / 'docs/validation/extension-compatibility'


class StoreWorkflowsTest(unittest.TestCase):
    def test_every_planned_command_has_one_workflow(self):
        plans = [json.loads((EVIDENCE / f'batch-{number}-plan.json').read_text()) for number in ('002', '003')]
        planned = [(item['store_name'], name) for plan in plans for item in plan['extensions'] for name in item['commands']]
        self.assertCountEqual(planned, [(case.extension, case.command) for case in cases.CASES])

    def test_typeid_helpers_match_the_published_example(self):
        self.assertEqual(cases.SPEC_TYPEID, 'prefix_' + cases.typeid_suffix(cases.SPEC_UUID))
        self.assertEqual(int(cases.SPEC_UUID.replace('-', ''), 16), cases.crockford(cases.SPEC_TYPEID.removeprefix('prefix_')))

    def test_lines_reject_a_wrong_count_and_repeats(self):
        self.assertEqual(['a', 'b'], cases.lines('a\r\nb', 2))
        for clip in ('a', 'a\na', 'a\nb\nc'):
            with self.assertRaises(driver.WorkflowError):
                cases.lines(clip, 2)

    def test_passwords_need_the_right_length_and_characters(self):
        cases.check_password('abcdefghijkmn2$q', 16)
        for value in ('abc2$', 'abcdefghijkmnopq', 'abcdefghijkmn2qq', 'abcdefghijkmn0$q'):
            with self.assertRaises(driver.WorkflowError):
                cases.check_password(value, 16)

    def test_search_results_match_title_and_extension(self):
        match = driver.Screen.result('Count', 'Word Count')
        self.assertTrue(match({'content-desc': 'Count. Word Count'}))
        self.assertTrue(match({'content-desc': 'Count. Word Count. Alias c'}))
        self.assertFalse(match({'content-desc': 'Count. Word Counter'}))
        self.assertFalse(match({'text': 'Count'}))

    def test_a_screen_that_keeps_moving_is_not_read_from_an_earlier_dump(self):
        class Moving(driver.Screen):
            saved = b'<hierarchy><node text="earlier"/></hierarchy>'

            def adb(self, *values):
                if 'rm -f /sdcard/ui.xml' in values[-1]:
                    self.saved = b''
                return self.saved if 'cat' in values else b''

        with mock.patch.object(driver.time, 'sleep'), self.assertRaises(driver.WorkflowError):
            Moving('adb', 'serial', Path()).nodes()

    def test_archive_files_are_listed_from_the_package_folder(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / 'a.zip'
            with zipfile.ZipFile(path, 'w') as archive:
                archive.writestr('name/package.json', '{}')
                archive.writestr('name/assets/icon.png', 'x')
            self.assertEqual({'package.json', 'assets/icon.png'}, set(driver.archive_files(path, 'name/package.json')))


if __name__ == '__main__':
    unittest.main()
