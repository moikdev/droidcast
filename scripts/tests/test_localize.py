import importlib.util
import json
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).resolve().parents[1] / 'localize.py'
spec = importlib.util.spec_from_file_location('localize', SCRIPT)
localize = importlib.util.module_from_spec(spec)
spec.loader.exec_module(localize)


class LocalizeTest(unittest.TestCase):
    def setUp(self):
        self.folder = tempfile.TemporaryDirectory()
        self.addCleanup(self.folder.cleanup)
        self.addCleanup(setattr, localize, 'RES', localize.RES)
        localize.RES = Path(self.folder.name)

    def convert(self, source, slice_name='clips'):
        extractor = localize.Extractor(slice_name)
        text = extractor.convert(source)
        localize.write(localize.file_of(slice_name, 'en'), extractor.entries)
        return text, localize.read(localize.file_of(slice_name, 'en'))

    def test_values_become_numbered_places(self):
        text, found = self.convert('Text(tr("Delete “$name” from ${folder.name("a, b")}?"))')
        self.assertEqual(text, 'Text(tr(R.string.clips_delete_from, name, folder.name("a, b")))')
        self.assertEqual(found, {'clips_delete_from': 'Delete “%1$s” from %2$s?'})

    def test_same_text_gets_one_name_and_shared_words_come_first(self):
        self.convert('tr("Done")', 'strings')
        text, found = self.convert('tr("Done"); tr("Open it"); R.string("Open it")')
        self.assertEqual(text, 'tr(R.string.done); tr(R.string.clips_open_it); R.string.clips_open_it')
        self.assertEqual(list(found), ['clips_open_it'])

    def test_count_is_the_first_value(self):
        text, found = self.convert('trCount(items.size, "Delete ${items.size} clip in $app", "Delete ${items.size} clips in $app")')
        self.assertEqual(text, 'trCount(R.plurals.clips_delete_clips_in, items.size, app)')
        self.assertEqual(found['clips_delete_clips_in'], {'one': 'Delete %1$d clip in %2$s', 'other': 'Delete %1$d clips in %2$s'})

    def test_a_name_android_refuses_is_changed(self):
        self.assertEqual(self.convert('tr("Continue")', 'strings')[0], 'tr(R.string.continue_text)')

    def test_text_survives_the_file(self):
        for value in ("It's 5% \"new\"", 'a\nb', ' space ', '@home', '\\', '<b> & c', '"quoted"'):
            path = Path(self.folder.name) / 'one.xml'
            localize.write(path, {'a': value})
            self.assertEqual(localize.read(path)['a'], value)

    def test_fill_takes_tinycast_only_where_the_english_is_the_same(self):
        self.convert('tr("Delete “$name”?"); tr("Only here"); trCount(n, "$n item", "$n items")')
        unit = lambda value: {'stringUnit': {'value': value}}
        catalog = {'strings': {
            'Delete “%@”?': {'localizations': {'de': unit('„%@“ löschen?')}},
            '%lld items': {'localizations': {'de': {'variations': {'plural': {'one': unit('%lld Objekt'), 'other': unit('%lld Objekte')}}}}}}}
        source = Path(self.folder.name) / 'tinycast'
        source.mkdir()
        (source / 'Localizable.xcstrings').write_text(json.dumps(catalog))
        localize.fill(source, False)
        self.assertEqual(localize.read(localize.file_of('clips', 'de')), {
            'clips_delete': '„%1$s“ löschen?', 'clips_items': {'one': '%1$d Objekt', 'other': '%1$d Objekte'}})

    def test_worksheet_adds_a_missing_language(self):
        self.convert('tr("Open it")')
        sheet = Path(self.folder.name) / 'sheet.txt'
        sheet.write_text('# clips_open_it\tOpen it\nde Öffnen\nfr \n')
        localize.apply(sheet)
        self.assertEqual(localize.read(localize.file_of('clips', 'de')), {'clips_open_it': 'Öffnen'})
        self.assertEqual(localize.read(localize.file_of('clips', 'fr')), {})


if __name__ == '__main__':
    unittest.main()
