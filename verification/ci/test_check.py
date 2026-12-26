"""The verifier itself must fail closed on incomplete suites and stale output."""
import gzip
from contextlib import redirect_stdout
import io
import os
from pathlib import Path
import struct
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
import warnings
import zipfile
import zlib

import check
import terrain


class VerificationTest(unittest.TestCase):
    def test_independent_acoustic_sets_must_match_even_with_the_same_case_count(self):
        with TemporaryDirectory() as directory:
            root = Path(directory)
            case = '<testsuite><testcase classname="{}" name="{}"/></testsuite>'
            def write(name, method):
                (root/f'TEST-{name}.xml').write_text(case.format(name,method),'utf8')
            write('com.example.audio.soundfield.dsp.DelayTest','wrap')
            write('com.example.client.ClientPerformanceModeTest','shared')
            write('com.example.other.UITest','gui')
            original = check.acoustic_cases(root)
            self.assertEqual(len(original),2)
            check.compare_cases(original,check.acoustic_cases(root))
            write('com.example.audio.soundfield.dsp.DelayTest','different')
            with self.assertRaisesRegex(ValueError,'wrap'):
                check.compare_cases(original,check.acoustic_cases(root))

    def test_only_maven_resolution_rate_limits_retry_the_same_invocation_once(self):
        output = ("FAILURE: Build failed with an exception.\n"
                  "> Could not resolve all files for configuration ':compileClasspath'.\n"
                  " > Could not HEAD 'https://repo.maven.apache.org/maven2/example/1/example-1.pom'. "
                  "Received status code 429 from server: Too Many Requests")

        def command(log):
            return [sys.executable,'-c',f'print({log!r}); raise SystemExit(1)']

        with redirect_stdout(io.StringIO()) as log, patch('check.time.sleep') as wait:
            with patch('check.subprocess.run') as retry:
                for failure in (output.replace('429','403'), output.replace('.apache.org/', '.apache.org.example/'),
                                output.splitlines()[-1],output+'\nThere were failing tests.',
                                'Test.java:5: error: compilation failed\n'+output):
                    with self.assertRaises(subprocess.CalledProcessError):
                        check.gradle(command(failure), os.environ, True)
                retry.assert_not_called()
                wait.assert_not_called()
                cmd = command(output.replace('HEAD','GET'))
                retry.side_effect = subprocess.CalledProcessError(1,cmd)
                with self.assertRaises(subprocess.CalledProcessError):
                    check.gradle(cmd, os.environ, True)
                retry.assert_called_once_with(cmd,env=os.environ,cwd=check.ROOT,check=True)
                wait.assert_called_once_with(60)
            self.assertIn('Could not GET',log.getvalue())

    def test_declared_and_packaged_dependencies_match_and_are_stable_on_loom_1_8(self):
        a,b = 'META-INF/jars/a.jar','META-INF/jars/b.jar'
        metadata = {'jars':[{'file':a},{'file':b}]}
        check.check_nesting('1.21.1',metadata,[b,a,'other.json'])
        with self.assertRaises(ValueError):
            check.check_nesting('26.3',metadata,[a])
        metadata['jars'].reverse()
        with self.assertRaises(ValueError):
            check.check_nesting('1.21.4',metadata,[a,b])
        metadata['jars']=[{'file':a},{'file':a}]
        with self.assertRaises(ValueError):
            check.check_nesting('1.21.1',metadata,[a,a])

    def test_jar_contents_are_compared_independently_of_packaging(self):
        with TemporaryDirectory() as directory:
            jar=Path(directory)/'test.jar'
            entries=[('r.class',b'A'),('META-INF/jars/r.jar',b'B'),('a.json',b'C'),('mix.refmap.json',b'D')]
            def package(items, method=zipfile.ZIP_DEFLATED):
                with zipfile.ZipFile(jar,'w',compression=method) as out:
                    for name,data in items:
                        out.writestr(name,data)
                return check.fingerprints(jar)
            first=package(entries)
            self.assertEqual(first,package(reversed(entries),zipfile.ZIP_STORED))
            self.assertEqual({'mix.refmap.json'}, set(first['metadataFiles']))
            for index,key in enumerate(('classes','bundled','resources','metadata')):
                changed=list(entries)
                changed[index]=(entries[index][0],b'E')
                updated=package(changed)
                expected = {key, 'all'}
                if key == 'metadata':
                    expected.add('metadataFiles')
                self.assertEqual(expected,{k for k in first if first[k]!=updated[k]})
            with warnings.catch_warnings():
                warnings.simplefilter('ignore',UserWarning)
                with self.assertRaises(ValueError):
                    package(entries+entries)

    def test_reports_are_complete_and_unique(self):
        case = '<testcase classname="a" name="b">{}</testcase>'
        with TemporaryDirectory() as directory:
            root = Path(directory)
            suite = root/'TEST-a.xml'
            with self.assertRaises(ValueError):
                check.verify_xml(root, 1)
            for body in ('<skipped/>', '<error/>', '<failure/>'):
                suite.write_text('<testsuite tests="1">'+case.format(body)+'</testsuite>')
                with self.assertRaises(ValueError):
                    check.verify_xml(root, 1)
            for entry in ('<testcase/>','<testcase name="test"/>','<testcase classname="test"/>'):
                suite.write_text('<testsuite tests="1">'+entry+'</testsuite>')
                with self.assertRaises(ValueError):
                    check.verify_xml(root, 1)
            for count, copies, status in ((2,1,''), (1,1,'skipped="1"'), (2,2,'')):
                suite.write_text(f'<testsuite tests="{count}" {status}>'+case.format('')*copies+'</testsuite>')
                with self.assertRaises(ValueError):
                    check.verify_xml(root, 1)
            suite.write_text('<testsuite tests="1">'+case.format('')+'</testsuite>')
            with self.assertRaises(ValueError):
                check.verify_xml(root, 1, ['a.c'])
            with self.assertRaises(ValueError):
                check.verify_xml(root, 2)
            self.assertEqual(1, check.verify_xml(root, 1, ['a.b']))

    def test_anvil_payloads_can_be_read_independently(self):
        with TemporaryDirectory() as directory:
            saves = Path(directory)/'saves'
            terrain.generate(saves)
            with self.assertRaises(FileExistsError):
                terrain.generate(saves)
            self.assertFalse(list(saves.rglob('level.dat')))
            regions = list(saves.rglob('*.mca'))
            self.assertEqual(2, len(regions))
            for region in regions:
                _, rx, rz, _ = region.name.split('.')
                raw = region.read_bytes()
                codecs = []
                for index, entry in enumerate(struct.unpack_from('>1024I',raw)):
                    if not entry:
                        continue
                    x, z = 32*int(rx)+index%32, 32*int(rz)+index//32
                    start = (entry >> 8) * 4096
                    length, codec = struct.unpack_from('>IB',raw,start)
                    codecs.append(codec)
                    payload = raw[start+5:start+4+length]
                    if codec & 128:
                        self.assertEqual(1, length)
                        payload = region.with_name(f'c.{x}.{z}.mcc').read_bytes()
                    unpack = {1:gzip.decompress, 2:zlib.decompress, 3:lambda b:b}
                    data = unpack[codec & 127](payload)
                    self.assertIn(b'minecraft:stone', data)
                    self.assertIn(b'xPos'+struct.pack('>i',x), data)
                    self.assertIn(b'zPos'+struct.pack('>i',z), data)
                self.assertEqual([1,2,3,130], codecs)


if __name__ == '__main__':
    unittest.main()
