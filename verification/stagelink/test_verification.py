"""Offline checks for platform selection, test isolation and the unchanged colour gates."""
import json
import os
from pathlib import Path
from tempfile import TemporaryDirectory
from types import SimpleNamespace
import unittest
from unittest.mock import patch

import bank
import concert
import film_report
import fixture
import run
import wall


class LaunchTest(unittest.TestCase):
    def test_audio_setup_times_keep_the_signed_offset_but_no_device_name(self):
        line='[FILM-AUDIO-SETUP] 1,-27,9,310,1,342'
        data=concert.audio_setup_samples(line+'\r\n'+line+'\n'+line+',1\n'+line.replace(',1,342',',speakers,342'))
        self.assertEqual(len(data),2)
        self.assertEqual(data[0]['audioAnswerMs'],-27)
        self.assertEqual(data[0]['contextCreateMs'],310)
        self.assertEqual(data[0]['silentOutput'],1)

    def test_receiver_observations_are_bounded_numeric_samples_only(self):
        raw = '[FILM-RTP] 2,30,84,91,101,-1,3,130,132,2,1,0,9,1,1,0'
        samples = concert.receiver_samples('test '+raw+'\r\n'+raw+',123\n'+raw+'x\n'+raw[:-2])
        self.assertEqual(len(samples),1)
        self.assertEqual(samples[0]['receiveMs'],-1)
        self.assertEqual(samples[0]['generation'],2)
        self.assertEqual(samples[0]['decodingMs'],3)
        self.assertEqual(samples[0]['totalJitterBufferMs'],9)
        self.assertFalse(concert.receiver_samples(raw.replace('2,30','2,1234567')))

    def test_installer_profile_can_inherit_only_the_expected_vanilla_version(self):
        with TemporaryDirectory() as directory:
            mc=Path(directory)
            version='1.21.4'
            base=mc/'versions'/version
            base.mkdir(parents=True)
            parent={'id':version,'libraries':[{'name':'vanilla'}],'assets':'19'}
            (base/(version+'.json')).write_text(json.dumps(parent),'utf8')
            loader=run.PROFILES[version]
            folder=mc/'versions'/f'fabric-loader-{loader}-{version}'
            folder.mkdir()
            metadata=folder/(folder.name+'.json')
            child={'libraries':[{'name':'net.fabricmc:fabric-loader:'+loader}],'inheritsFrom':version}
            metadata.write_text(json.dumps(child),'utf8')
            profile,combined,client=run.installation(mc,version)
            self.assertEqual(folder,profile)
            self.assertEqual(base/(version+'.jar'),client)
            self.assertEqual('19',combined['assets'])
            self.assertEqual(child['libraries']+parent['libraries'],combined['libraries'])
            for invalid in ('1.21.1','../elsewhere'):
                child['inheritsFrom']=invalid
                metadata.write_text(json.dumps(child),'utf8')
                with self.assertRaises(ValueError):
                    run.installation(mc,version)

    def test_merged_profile_and_api_selection_reject_ambiguous_builds(self):
        with TemporaryDirectory() as directory:
            mc=Path(directory)
            for version, loader in run.PROFILES.items():
                folder=mc/'versions'/f'{version}-Fabric {loader}'
                mods=folder/'mods'
                mods.mkdir(parents=True)
                (folder/(folder.name+'.json')).write_text(json.dumps({
                    'libraries':[{'name':'net.fabricmc:fabric-loader:'+loader}]}),'utf8')
                profile,_,client=run.installation(mc,version)
                self.assertEqual(folder,profile)
                self.assertEqual(folder/(folder.name+'.jar'),client)
                (mods/'fabric-api-wrong+0.0.jar').touch()
                with self.assertRaises(FileNotFoundError):
                    run.fabric_api(mc,profile,version)
                chosen=mods/('fabric-api-release+'+version+'.jar')
                chosen.touch()
                self.assertEqual(chosen,run.fabric_api(mc,profile,version))
                (mods/('fabric-api-second+'+version+'.jar')).touch()
                with self.assertRaises(ValueError):
                    run.fabric_api(mc,profile,version)

    def test_every_relay_session_must_close_before_client_exit(self):
        with TemporaryDirectory() as directory:
            log=Path(directory)/'traffic'
            lines=[f'[WebRTC] [session {i:08x}] created by localhost' for i in range(7)]
            lines.extend(f'[WebRTC] [session {i:08x}] closed: terminated' for i in range(6))
            log.write_text('\n'.join(lines),'utf8')
            self.assertFalse(concert.relay_drained(log))
            lines.append('[WebRTC] [session 00000006] closed: peer connection closed')
            log.write_text('\n'.join(lines),'utf8')
            self.assertTrue(concert.relay_drained(log))
            log.write_text('','utf8')
            self.assertFalse(concert.relay_drained(log))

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


class BankTest(unittest.TestCase):
    def test_slow_frames_stay_in_the_sample_distribution(self):
        times=[i*1_000_000 for i in range(1,121)]
        times[-1]=3_000_000_000
        self.assertEqual(bank.summarize(times[::-1]),
                         dict(count=120,medianMs=60.5,p95Ms=114,p99Ms=119,maxMs=3000,meanMs=84.5))
        for samples in (times[1:],times+[2],times[:-1]+[0],times[:-1]+[True]):
            with self.assertRaises(ValueError):
                bank.summarize(samples)

    def test_graphics_are_installed_only_for_the_requested_cameras(self):
        def roles(mics=False,lamps=None):
            return concert.camera_roles(SimpleNamespace(mics=mics,lamp_bank=lamps))
        self.assertEqual(roles(),'b')
        self.assertEqual(roles(mics=True),'ac')
        self.assertEqual(roles(lamps=64),'a')


class WallTest(unittest.TestCase):
    @staticmethod
    def good():
        return {'wall':[9]*6, 'motion':[18]*6, 'resume':[11]*6, 'pause':[0,1,2,1,0,0]}

    def test_batch_remeasures_screens_and_rejects_late_paint_or_retained_content(self):
        version = '1.21.1'
        build = {'editions':{version:{'jarSha256':'a'*64}}}
        data = dict(version=version, jarSha256='a'*64, clipSha256='b'*64, relay=True, turn=False,
                    source='show', clients=2, verified=True, browserExit=0, exit=[0,0],
                    upstreams=1, subscriptions=6, colourSamples=self.good(),
                    openingMs=dict(frame=140,viewPaint=176,worldFrame=190,shot=250),
                    resumeMs=dict(resubscribe=0,videoOffer=2,videoSent=3,videoAnswer=100,
                                  videoTrack=130,firstVideoFrame=220,viewPaint=260,worldFrame=300,shot=320),
                    **{k:True for k in film_report.CHECKS})
        with TemporaryDirectory() as directory, patch('film_report.measure',return_value=self.good()):
            path = Path(directory)/'result.json'
            for name in wall.SHOTS:
                (path.parent/f'{version}-film-{name}.png').write_bytes(b'test')
            def batch():
                path.write_text(json.dumps(data),'utf8')
                return film_report.report([path],build)
            self.assertEqual(batch()['groups'][0]['verified'],1)
            data['resumeMs']['worldFrame']=321
            data['openingMs']['url']='private'
            data['extra']='private'
            result=batch()
            group=result['groups'][0]
            self.assertEqual((group['opening'],group['freshRejoin'],group['verified']),(1,0,0))
            self.assertNotIn('private',json.dumps(result))
            data['openingMs']['viewPaint']=300
            self.assertEqual(batch()['groups'][0]['opening'],0)
            with self.assertRaisesRegex(ValueError,'distinct'):
                film_report.report([path,path],build)
            data['colourSamples']['wall'][0]=8
            with self.assertRaisesRegex(ValueError,'PNG'):
                batch()
            data['jarSha256']='c'*64
            with self.assertRaisesRegex(ValueError,'JAR'):
                batch()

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

    def test_stale_visible_frame_fails_even_with_all_six_bands(self):
        wall.verify_samples(self.good())
        good=dict(resubscribe=18,videoOffer=147,videoSent=163,videoAnswer=207,
                  videoTrack=244,firstVideoFrame=305,viewPaint=322,worldFrame=380,shot=469)
        self.assertTrue(wall.fresh_rejoin(good))
        # In a 1.21.1 run the picture still passed with 16/18 samples on
        # every stripe, despite the answer arriving after the capture.
        self.assertFalse(wall.fresh_rejoin(dict(resubscribe=16,videoOffer=272,videoSent=405,
                                               shot=469,videoAnswer=1012)))
        for name in good:
            self.assertFalse(wall.fresh_rejoin({k:v for k,v in good.items() if k!=name}))
        for name in ('videoAnswer','videoTrack','firstVideoFrame','viewPaint','worldFrame'):
            self.assertFalse(wall.fresh_rejoin({**good, name:470}))


if __name__ == '__main__':
    unittest.main()
