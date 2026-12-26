"""Guards for the same-edition upgrade probe. No external profile or world."""
import gzip
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from persistence import catalog_marker, inspect, source_for


class SaveFixtureTest(unittest.TestCase):
    def test_requires_both_explicit_and_shutdown_flush(self):
        log = """[SL-SAVE] terrain checked
[SL-SAVE] queue=6,7,8
[SaveSafety] world-save window OPEN (saveAll)
[SaveSafety] save done flush=true force=true ok=true ms=14
[SaveSafety] saveAll done flush=true force=true ok=true ms=15
[SaveSafety] world-save window CLOSE (saveAll)
[SL-SAVE] checked pass=1
[SaveSafety] world-save window OPEN (shutdown)
[SaveSafety] shutdown ENTER
[SaveSafety] save done flush=true force=false ok=true ms=73
[SaveSafety] world-save window CLOSE (shutdown)
[SaveSafety] shutdown EXIT
"""
        with TemporaryDirectory() as folder:
            path = Path(folder) / 'synthetic.log'
            path.write_text(log, 'utf8')
            result = inspect(path, 1)
            self.assertEqual(result['queue'], [6, 7, 8])
            self.assertEqual(result['forcedSaveMs'], [15])
            self.assertEqual(result['windowsClosed'], 2)
            self.assertTrue(result['terrain'] and result['shutdown'])
            for original, changed in (
                    ('terrain checked', ''), ('checked pass=1', 'checked pass=0'),
                    ('flush=true force=true', 'flush=false force=true'),
                    ('flush=true force=false', 'flush=false force=false'),
                    ('shutdown EXIT', 'stop EXIT'), ('CLOSE (saveAll)', 'CLOSE (save)'),
                    ('saveAll done', 'save done'), ('ok=true', 'ok=false')):
                path.write_text(log.replace(original, changed), 'utf8')
                self.assertRaises(AssertionError, inspect, path, 1)
            for error in ('[SaveSafety] save FAILED', 'Failed to save chunk', 'Failed to save data'):
                path.write_text(log + error, 'utf8')
                self.assertRaises(AssertionError, inspect, path, 1)

    def test_missing_or_ambiguous_catalog_is_not_a_privacy_pass(self):
        body = b'mq_old https://stage.example/a.wav'
        with TemporaryDirectory() as folder:
            root = Path(folder)
            legacy = root / 'data/miningqwq_music_library.dat'
            modern = root / 'data/miningqwq/music_library.dat'
            modern.parent.mkdir(parents=True)
            (root/'data/miningqwq_music_library.dat.bak').write_bytes(gzip.compress(body))
            self.assertRaises(AssertionError, catalog_marker, root)
            modern.write_bytes(gzip.compress(b'empty catalog'))
            self.assertRaises(AssertionError, catalog_marker, root)
            modern.write_bytes(gzip.compress(body + b'mq-obsolete-test-link'))
            self.assertTrue(catalog_marker(root))
            modern.write_bytes(gzip.compress(body))
            self.assertFalse(catalog_marker(root))
            legacy.write_bytes(gzip.compress(body))
            self.assertRaises(AssertionError, catalog_marker, root)

    def test_read_only_loaded_chunk_checks_on_every_edition(self):
        for v in ('1.21.1','1.21.4','26.3'):
            code = source_for(v)
            self.assertNotIn('world.getChunk(', code)
            self.assertIn('LoadedWorldAccess.getChunk(', code)
            self.assertIn('Blocks.BEDROCK', code)
            self.assertIn('Blocks.AMETHYST_BLOCK', code)
            self.assertIn('s.saveEverything(' if v=='26.3' else 's.saveAll(', code)
