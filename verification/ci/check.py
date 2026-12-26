"""Build public editions, inspect fresh JUnit results and compare packaged media code."""
import argparse
from hashlib import sha256
import json
import os
from pathlib import Path
import re
import subprocess
import sys
from tempfile import TemporaryDirectory
import time
import xml.etree.ElementTree as xml
import zipfile

from terrain import generate

ROOT = Path(__file__).resolve().parents[2]
VERSIONS = ('1.21.1', '1.21.4', '26.3')
MIN_TESTS = {'1.21.1':545, '1.21.4':544, '26.3':561}
ACOUSTIC = {'1.21.1':('registeredMaterials', 'test'), '26.3':('acousticParity',)}
ARCHIVE = 'com.example.util.WorldArchiveScanTest.scansReadableTerrainInIsolatedWorlds'


def verify_xml(folder, minimum, required=()):
    suites = [xml.parse(f).getroot() for f in sorted(folder.glob('TEST-*.xml'))]
    cases = [c for suite in suites for c in suite.iter('testcase')]
    ids = [(case.get('classname') or '')+'.'+(case.get('name') or '') for case in cases]
    missing = set(required) - set(ids)
    if (missing or len(cases) < minimum or len(set(ids)) != len(cases)
            or any(not c.get('classname') or not c.get('name') for c in cases)
            or any(s.tag!='testsuite' for s in suites)
            or any(len(list(s.iter('testcase'))) != int(s.get('tests',-1)) for s in suites)):
        raise ValueError(f'Incomplete {folder.name} suite, {len(cases)} tests, missing {sorted(missing)}')
    for field in ('failure', 'error', 'skipped'):
        attr = 'skipped' if field == 'skipped' else field+'s'
        if any(int(s.get(attr, 0)) or s.find('.//'+field) is not None for s in suites):
            raise ValueError(f'{field} in {folder.name}')
    return len(cases)


def acoustic_cases(directory):
    # Compare actual discoveries, including method names. A replacement test can
    # otherwise conceal a port dropping one class while preserving the count.
    return {case.get('classname')+'.'+case.get('name')
            for report in directory.glob('TEST-com.example.*.xml')
            if 'soundfield.' in report.name or report.name.endswith('.ClientPerformanceModeTest.xml')
            for case in xml.parse(report).iter('testcase')
            if case.get('classname').startswith('com.example.audio.soundfield.')
            or case.get('classname') == 'com.example.client.ClientPerformanceModeTest'}


def compare_cases(reference, candidate):
    if reference != candidate:
        raise ValueError(f'Acoustic suite mismatch. Missing {sorted(reference-candidate)}, '
                         f'extra {sorted(candidate-reference)}')


def check_jar(directory, edition):
    matching = []
    for candidate in directory.glob('MiningQwQ-*.jar'):
        if candidate.name.endswith(('-sources.jar', '-dev.jar', '-javadoc.jar')):
            continue
        with zipfile.ZipFile(candidate) as jar:
            if 'fabric.mod.json' not in jar.namelist():
                continue
            metadata = json.loads(jar.read('fabric.mod.json'))
            classifier = '-mc26.3-public' if edition=='26.3' else ''
            if candidate.name != 'MiningQwQ-'+metadata['version']+classifier+'.jar':
                continue
            if (metadata['id']!='miningqwq' or metadata['depends']['minecraft']!=edition or
                    metadata['depends']['java']!=('>=25' if edition=='26.3' else '>=21')):
                raise ValueError('Edition or Java requirement differs')
            if len([path for path in jar.namelist() if path.startswith('META-INF/jars/rinku-')])!=1:
                raise ValueError('Expected one bundled Rinku')
            check_nesting(edition, metadata, jar.namelist())
            for f in sorted((ROOT/'src/main/resources/com/example/screening').glob('*')):
                if f.is_file() and f.read_bytes() != jar.read('com/example/screening/'+f.name):
                    raise ValueError(f'Packaged screening resource differs: {f.name}')
            matching.append(candidate)
    if len(matching) != 1:
        raise ValueError('Expected a unique release jar in a clean output directory')
    return matching[0]


def check_nesting(edition, metadata, entries):
    declared = [item['file'] for item in metadata['jars']]
    bundled = sorted(name for name in entries if name.startswith('META-INF/jars/') and name.endswith('.jar'))
    if not bundled or sorted(declared) != bundled or len(set(declared)) != len(declared):
        raise ValueError('Bundled libraries and fabric.mod.json differ')
    if edition.startswith('1.21.') and declared != bundled:
        raise ValueError('Unstable Loom nested jar order in fabric.mod.json')


def fingerprints(path):
    """Compare ZIP packaging independently from uncompressed contents on different builders."""
    groups = {key:sha256() for key in ('classes','bundled','metadata','resources','all')}
    metadata_hashes = {}
    with zipfile.ZipFile(path) as archive:
        names = archive.namelist()
        if len(set(names))!=len(names):
            raise ValueError('Duplicate archive entry')
        for name in sorted(names):
            if name.endswith('/'):
                continue
            if name.startswith('META-INF/jars/'):
                key = 'bundled'
            elif name.endswith('.class'):
                key = 'classes'
            elif name.startswith('META-INF/') or name.endswith(('refmap.json','fabric.mod.json')):
                key = 'metadata'
            else:
                key = 'resources'
            raw = name.encode('utf8')
            digest = sha256(archive.read(name)).digest()
            if key == 'metadata':
                metadata_hashes[name] = digest.hex()
            entry = len(raw).to_bytes(4,'big')+raw+digest
            groups[key].update(entry)
            groups['all'].update(entry)
    return {key:digest.hexdigest() for key,digest in groups.items()} | {'metadataFiles': metadata_hashes}


def gradle(cmd, env, backoff):
    if backoff:
        # A shared runner can exhaust Maven Central's per-address quota. Retry
        # only that Gradle invocation and only a classpath resolution failure.
        # Never rerun a failed test, switch repositories or skip verification.
        failed = resolving = limited = other = False
        with subprocess.Popen(cmd, env=env, cwd=ROOT, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                              text=True, errors='replace') as process:
            for line in process.stdout:
                print(line, end='', flush=True)
                if line.startswith('FAILURE: Build failed with an exception.'):
                    failed = True
                if 'There were failing tests' in line or ' tests completed, ' in line or 'error: ' in line:
                    other = True
                if failed and 'Could not resolve all files for configuration' in line:
                    resolving = True
                if resolving and re.search(r"Could not (?:HEAD|GET) 'https://repo\.maven\.apache\.org/maven2/[^']+'"
                                           r'\. Received status code 429\b', line):
                    limited = True
        if not process.returncode:
            return
        if other or not limited or process.returncode != 1:
            raise subprocess.CalledProcessError(process.returncode, cmd)
        print('Maven Central HTTP 429 during dependency resolution. Retrying once after 60 seconds.',flush=True)
        time.sleep(60)
    subprocess.run(cmd, env=env, cwd=ROOT, check=True)


def run(edition, tasks, args, capture, saves=None):
    port = ROOT if edition=='1.21.4' else ROOT/'ports'/edition
    if tasks[0]=='registeredMaterials':
        port = ROOT/'verification/acoustics-1.21.1'
    env = dict(os.environ, MQ_AUDIO_CAPTURE=str(capture))
    if tasks[0]=='build':
        env['MQ_WEB_PROBE'] = str(capture/'screen-probe.js')
    for number in ((21,25) if edition=='26.3' else (21,)):
        home = os.environ.get(f'JAVA{number}_HOME')
        if not home or not (Path(home)/'bin'/('java.exe' if os.name=='nt' else 'java')).is_file():
            raise ValueError(f'Set JAVA{number}_HOME to the JDK directory')
        env['JAVA_HOME'] = str(Path(home).resolve())
    wrapper = (port if edition=='26.3' else ROOT)/('gradlew.bat' if os.name=='nt' else 'gradlew')
    cmd = [str(wrapper), '-p', str(port), '--console=plain']
    if args.offline:
        cmd.append('--offline')
    if saves:
        cmd.append('-PworldArchiveScanSaves='+str(saves))
    cmd.extend(tasks)
    gradle(cmd, env, args.maven_backoff)


def build(edition, args, saves):
    output = ROOT/'build'
    if edition!='1.21.4':
        output /= 'minecraft-'+edition
    capture = args.out/edition
    capture.mkdir()
    run(edition, ['build','test','--rerun'], args, capture, saves)
    required = [
        ARCHIVE,
        'com.example.audio.ConcertStartTest.preparationUsesExistingLeadAndPreservesTheFirstSample',
        'com.example.audio.NeteaseMaterializationCoordinatorTest.completionCallbackCanRetryBeforeWorkerReturns',
        'com.example.audio.PlaybackSharingTest.consentIsPerConnectionAndAnOldCallbackCannotUseANewGrant',
        'com.example.audio.SharedPlayUrlRelayTest.onlyAnExplicitProviderMayAnswerItsOwnActiveServerRequest',
        'com.example.audio.soundfield.render.SpeakerAlignmentTest.highRateCalibrationDoesNotHitTheOld65536FrameCeiling',
        'com.example.audio.soundfield.render.RetiringFieldTest.freesCabinetHistoriesAfterFadingWhileTheRoomStillRings',
        'com.example.stagelink.ScreeningBridgeTest.staleVideoCannotStartAReplacementDelayHistory',
        'com.example.stagelink.ScreeningTest.absentVideoGetsOneRetryWhileTheSeatRemainsActive',
        'com.example.util.MediaReferencesTest.sessionStampOnlyChangesTheFourMarkerPrefixes',
        'com.example.network.MediaPublicationTest.oldSceneKeepsFixturesVolumeAndPublicPageWhileRemovingJustTheGrant',
        'com.example.client.BrowserRetirementTest.cancelledBeforeCreateAndDuplicateCloseWaitForAStableView',
        'com.example.stagelink.ScreeningBridgeTest.negotiationWakesOnceAndNeverRevivesACancelledBridge',
        'com.example.stagelink.ScreeningPaintTest.paintDuringTerrainRenderingReachesAllTilesInThisFrame',
        'com.example.client.render.field.StageBeamTest.lensDetailCannotChangeAnyShaftOrReceiverVertex',
        'com.example.audio.soundfield.PipelineLifecycleTest.deviceLossDetachesAndClosesOffThreadWithoutAdvancingTheClock',
        'com.example.audio.soundfield.SoundfieldMixCoordinatorTest.disconnectAndInputNeverWaitForTheDeviceProbe',
        'com.example.audio.soundfield.propagation.LoadedRayTest.anUnloadedGapStopsTheRayBeforeASecondLoadedIsland',
        'com.example.network.ConsoleAccessRateTest.twoBunchedEditsBorrowOnlyOneFutureSlot',
        'com.example.stagelink.AssetCacheTest.badHeadersAndWrongBodiesAreBothRepairable',
        'com.example.stagelink.AssetChecksTest.revokingConsentInvalidatesAnAlreadyQueuedReplyEvenAfterRejoin',
        'com.example.stagelink.ScreeningTest.aRouteChangeDuringJoinNeedsFreshConsent',
        'com.example.stagelink.ScreeningPaintTest.aCompletePaintBetweenTicksIsAvailableOnTheNextWorldRender',
        'com.example.stagelink.ShowClientEditTest.anotherOperatorsEditBetweenPressAndReleaseInvalidatesTheIndex',
        'com.example.stagelink.RelayNegotiationsTest.simultaneousJoinsNeverRaiseTheHttpConcurrencyLimit',
        'com.example.stagelink.MicInputTest.hotPlugKeepsTheChosenHandleAndCannotSilentlySelectItsNamesake',
        'com.example.stagelink.MicInputTest.keyUpClosesABlockedInputOnceAndOffTheCallerThread',
        'com.example.stagelink.SongRelayWindowTest.steadyOverrunExhaustsTheBoundedQueueInsteadOfBorrowingAcrossWindows',
        'com.example.stagelink.ScreeningPumpTest.onlyFillsRenderGapsAndExpiresAcrossClockWrap',
        'com.example.client.render.PresentationHistoryTest.maxDelayFitsAtEveryProfileWithoutRetainingUnusedSlots',
        'com.example.audio.soundfield.propagation.GeometryListeningTest.sameScoreRevealsMaterialAndGeometryWithoutRoomPresets',
    ]
    if edition=='26.3':
        required.append('com.example.client.render.BrowserPixelUploadTest.fullRowsMatchTheBundledRinkuIncludingOffsetOddWidthAndAlpha')
    tests = verify_xml(output/'test-results/test', MIN_TESTS[edition], required)
    common = acoustic_cases(output/'test-results/test')
    if len(common) < 194:
        raise ValueError('Incomplete common soundfield and performance tests')
    jar = check_jar(output/'libs', edition)
    report = dict(tests=tests, jar=jar.name, jarSha256=sha256(jar.read_bytes()).hexdigest(),
                  sharedAcousticTests=len(common),
                  acousticCaseSha256=sha256('\n'.join(sorted(common)).encode('utf8')).hexdigest(),
                  contentsSha256=fingerprints(jar))
    if edition in ACOUSTIC:
        independent = ROOT/'verification/acoustics-1.21.1/build' if edition=='1.21.1' else output
        tasks = ACOUSTIC[edition]
        separate = args.out/(edition+'-acoustics')
        separate.mkdir()
        run(edition, [arg for task in tasks for arg in (task,'--rerun')], args, separate)
        counts = {task:verify_xml(independent/'test-results'/task,1) for task in tasks}
        compare_cases(common, acoustic_cases(independent/'test-results'/tasks[-1]))
        report['independentOverlapping'] = counts
        for name in ['concert.pcm', 'alignment.pcm', *(f'geometry/{s}.{ext}' for s in ('open','hall','rock','lined')
                                     for ext in ('csv','pcm'))]:
            if (capture/name).read_bytes() != (separate/name).read_bytes():
                raise ValueError('Isolated acoustic path differs from the main render')
    return report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--edition', choices=VERSIONS, help='Default runs all three editions')
    network = parser.add_mutually_exclusive_group()
    network.add_argument('--offline', action='store_true', help='Use an already populated Gradle cache')
    network.add_argument('--maven-backoff', action='store_true', help='Retry a Maven Central HTTP 429 once after 60 s')
    parser.add_argument('--out', type=Path, required=True, help='New directory for summary and PCM captures')
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument('--saves-root', type=Path, help='Isolated parent of <edition>/saves/probe generated by fixture.py')
    mode.add_argument('--format-samples', action='store_true', help='CI only, generate Anvil samples without a game installation')
    args = parser.parse_args()
    args.out = args.out.resolve()
    args.out.mkdir(parents=True, exist_ok=False)
    summary = {'archiveInput':'synthetic-anvil' if args.format_samples else 'isolated-saves', 'editions':{}}
    with TemporaryDirectory(prefix='mq-archive-check-') as temp:
        for version in ([args.edition] if args.edition else VERSIONS):
            if args.format_samples:
                saves = Path(temp)/version/'saves'
                generate(saves)
            else:
                saves = args.saves_root.resolve()/version/'saves'
                if (not (saves/'probe/level.dat').is_file() or saves.is_symlink() or saves.parent.is_symlink()
                        or any(p.is_symlink() for p in saves.rglob('*'))
                        or any(p.name != 'probe' and p.is_dir() for p in saves.iterdir())):
                    raise ValueError(f'Missing or redirected disposable {version} save')
            summary['editions'][version] = build(version,args,saves)
    if len({edition['acousticCaseSha256'] for edition in summary['editions'].values()}) != 1:
        raise ValueError('The editions did not execute the same acoustic cases')
    subprocess.run([sys.executable,ROOT/'verification/listening/compare.py',
                    *(args.out/v for v in summary['editions']), '--out', args.out/'listening'], check=True)
    summary['fullTests'] = sum(s['tests'] for s in summary['editions'].values())
    text = json.dumps(summary, indent=2)
    (args.out/'verified.json').write_text(text+'\n', 'utf8')
    print(text)


if __name__ == '__main__':
    main()
