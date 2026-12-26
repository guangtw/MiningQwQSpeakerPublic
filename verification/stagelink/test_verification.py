"""Offline checks for platform selection, test isolation and the unchanged colour gates."""
import os
from pathlib import Path
from tempfile import TemporaryDirectory
from types import SimpleNamespace
import unittest
from unittest.mock import patch

import fixture
import run
import wall


class LaunchTest(unittest.TestCase):
    def test_platform_and_last_matching_rule(self):
        inputs = [
            {'name':'common'},
            {'name':'a:b:1:natives-linux'},
            {'name':'a:b:1:natives-windows'},
            {'name':'a:b:1:natives-linux-arm64'},
            {'name':'allow', 'rules':[{'action':'allow'},
                     {'action':'disallow', 'os':{'name':'windows'}}]},
            {'name':'windows', 'rules':[{'action':'allow', 'os':{'name':'windows'}}]},
            {'name':'arm', 'rules':[{'action':'allow', 'os':{'arch':'arm64'}}]},
        ]
        self.assertEqual(['common','a:b:1:natives-linux','allow'], list(run.libraries_for(inputs,'linux')))
        self.assertEqual(['common','a:b:1:natives-windows','windows'], list(run.libraries_for(inputs,'windows')))

    def test_separate_cef_profiles_and_displays(self):
        with TemporaryDirectory() as directory, patch.dict(os.environ, {'STAGELINK_DISPLAY_B':':117'}):
            a, b = (run.client_environment(Path(directory)/role) for role in 'ab')
            self.assertEqual(':117',b['DISPLAY'])
            names = ['LOCALAPPDATA', 'APPDATA']
            if os.name != 'nt':
                names.extend(['HOME','XDG_DATA_HOME','XDG_CACHE_HOME','XDG_CONFIG_HOME'])
            for name in names:
                self.assertNotEqual(a[name],b[name])
                self.assertTrue(Path(b[name]).is_relative_to(Path(directory)/'b'))

    def test_fixture_never_replaces_a_save(self):
        with TemporaryDirectory() as directory:
            dest=Path(directory)/'saves'
            dest.mkdir()
            sentinel=dest/'existing'
            sentinel.write_bytes(b'keep')
            with self.assertRaises(FileExistsError):
                fixture.generate(SimpleNamespace(out=Path(directory)), Path(directory))
            self.assertEqual(b'keep',sentinel.read_bytes())

    def test_each_version_selects_flat_overworld_and_fixed_seed(self):
        for version in run.PROFILES:
            source = fixture.source_for(version)
            self.assertIn('WorldPresets.FLAT', source)
            self.assertIn('setSeed("31415926")', source)
            self.assertIn('"probe"', source)


class WallTest(unittest.TestCase):
    @staticmethod
    def good():
        return {'wall':[9]*6, 'motion':[18]*6, 'resume':[11]*6, 'pause':[0,1,2,1,0,0]}

    def test_opening_cannot_be_rescued_by_later_frames(self):
        samples = self.good()
        wall.verify_samples(samples)
        with self.assertRaisesRegex(AssertionError,'incomplete'):
            wall.verify_samples({'wall':samples['wall']})
        for counts in ([0]*6, [18]*5+[8], [18]*5):
            with self.assertRaisesRegex(AssertionError,'wall'):
                wall.verify_samples({**samples, 'wall':counts})

    def test_motion_resume_and_pause_are_independent(self):
        for name in ('motion','resume'):
            with self.assertRaisesRegex(AssertionError,name):
                wall.verify_samples({**self.good(),name:[8]*6})
        with self.assertRaisesRegex(AssertionError,'pause'):
            wall.verify_samples({**self.good(),'pause':[0,0,0,0,0,5]})


if __name__ == '__main__':
    unittest.main()
