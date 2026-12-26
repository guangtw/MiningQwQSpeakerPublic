"""Run a pair of isolated Windows Fabric clients against already built public jars."""
import argparse
import hashlib
import json
import math
import os
from pathlib import Path
import shutil
import struct
import subprocess
import tempfile
import time
import uuid
import wave
import zipfile

HERE = Path(__file__).resolve().parent
BUILD = HERE.parents[1] / 'build'
PROFILES = {'1.21.4': '0.19.1', '1.21.1': '0.18.6', '26.3': '0.20.1'}


def prepare(mc, version, tmp, jar, roles='ab'):
    modern = version == '26.3'
    jdk = Path(os.environ['JAVA25_HOME' if modern else 'JAVA21_HOME']) / 'bin'
    profile = mc / 'versions' / (version + '-Fabric ' + PROFILES[version])
    # Both Rinku builds request this same native revision. Check before launching.
    cef = mc / 'versions/1.21.4-Fabric 0.16.14/rinku-libraries'
    native = cef / 'jcef-v1/windows_amd64/2eb4ca2648bda91d1dfed81e9a37ba92e757aff9/libcef.dll'
    if not native.is_file():
        raise FileNotFoundError(native)
    meta = json.loads((profile / (profile.name + '.json')).read_text('utf8'))
    libs = []
    for entry in meta['libraries']:
        name = entry['name']
        if name == 'org.ow2.asm:asm:9.6' and not modern:
            continue
        if ':natives-' in name and not name.endswith('natives-windows'):
            continue
        if 'rules' in entry and not any(x.get('os', {}).get('name') == 'windows' for x in entry['rules']):
            continue
        group, art, ver, *ext = name.split(':')
        libs.append(mc / 'libraries' / group.replace('.', '/') / art / ver / ('-'.join([art, ver]+ext)+'.jar'))
    libs.append(profile / (profile.name + '.jar'))
    if not jar:
        folder = BUILD if version == '1.21.4' else BUILD / ('minecraft-' + version)
        jar = max((f for f in (folder / 'libs').glob('*public*.jar') if 'sources' not in f.name),
                  key=lambda f: f.stat().st_mtime)
    with zipfile.ZipFile(jar) as z:
        rinku, = [f for f in z.namelist() if f.startswith('META-INF/jars/rinku') and f.endswith('.jar')]
        (tmp / 'rinku.jar').write_bytes(z.read(rinku))
    cp = ';'.join(map(str, libs))
    subprocess.run([jdk/'javac.exe', '-cp', cp+';rinku.jar', '-proc:none', '-encoding', 'UTF-8',
                    '-d', 'classes', HERE/'Probe.java'], cwd=tmp, check=True)
    with zipfile.ZipFile(tmp / 'probe.jar', 'w') as z:
        z.writestr('fabric.mod.json', json.dumps(dict(schemaVersion=1, id='qa_stagelink', version='1',
                    environment='client', entrypoints={'client': ['qa.stagelink.Probe']})))
        for f in (tmp / 'classes').rglob('*.class'):
            z.write(f, f.relative_to(tmp / 'classes').as_posix())
        for name in ['probe.js', 'meter.js']:
            z.write(HERE / name, name)
    with wave.open(str(tmp / 'tone.wav'), 'wb') as wav:
        wav.setparams((1, 2, 48000, 0, 'NONE', 'not compressed'))
        wav.writeframes(b''.join(struct.pack('<h', int(3100*math.sin(i*math.pi*660/48000)))
                                 for i in range(48000))*24)
    for role in roles:
        game = tmp / role
        mods = game / 'mods'
        mods.mkdir(parents=True)
        for f in [tmp/'probe.jar', jar, next((profile / 'mods').glob('fabric-api-*.jar'))]:
            shutil.copy2(f, mods)
        shutil.copytree(cef, game/'rinku-libraries')
        (game/'appdata/Local').mkdir(parents=True)
        (game/'options.txt').write_text(('version:5023' if modern else 'version:3955') +
            '\nchatVisibility:2\nonboardAccessibility:false\ntutorialStep:none\npreferredGraphicsBackend:"opengl"'
            '\nrenderDistance:3\nsimulationDistance:5\npauseOnLostFocus:false\nmaxFps:45\n'
            + ('fov:-0.77\n' if role=='c' else ''), 'utf8')
        args = ['-Dprobe.dir='+str(tmp), '-Dprobe.role='+role, '-Dprobe.stop='+('stop' if modern else 'method_1592'),
                '-Xmx2G', '-XX:ActiveProcessorCount=5', '-XX:StackShadowPages=32', '--enable-native-access=ALL-UNNAMED',
                '--add-exports', 'java.base/jdk.internal.misc=ALL-UNNAMED', '-Dfile.encoding=UTF-8',
                '--add-opens', 'java.base/java.nio=ALL-UNNAMED', '-cp', cp,
                'net.fabricmc.loader.impl.launch.knot.KnotClient', '--version', version, '--gameDir', game,
                '--assetsDir', mc/'assets', '--assetIndex', meta['assets'], '--versionType', 'release',
                '--username', 'StageQA'+role, '--accessToken', '0', '--uuid', uuid.uuid4(), '--width', '1280' if role=='c' else '800',
                '--height', '800' if role=='c' else '480']
        (game/'game.args').write_text('\n'.join('"'+str(x).replace('\\','/')+'"' for x in args), 'utf8')
    return jdk, dict(version=version, jar=jar.name, rinku=Path(rinku).name,
                     jarSha256=hashlib.sha256(jar.read_bytes()).hexdigest())


def run(mc, version, tmp, out, jar):
    jdk, report = prepare(mc, version, tmp, jar)
    clients = []
    try:
        for role in 'ab':
            game = tmp / role
            local = game / 'appdata/Local'
            with (out / (version+'-'+role+'.log')).open('wb') as log:
                clients.append(subprocess.Popen([jdk/'java.exe', '@game.args'], cwd=game,
                    env={**os.environ, 'APPDATA': str(local.parent), 'LOCALAPPDATA': str(local)},
                    stdout=log, stderr=subprocess.STDOUT, creationflags=subprocess.CREATE_NO_WINDOW))
        for _ in range(150):
            if all((tmp / (role+'-result')).exists() for role in 'ab') or any(p.poll() is not None for p in clients):
                break
            time.sleep(1)
    finally:
        (tmp/'stop').touch()
        for p in clients:
            try:
                p.wait(15)
            except subprocess.TimeoutExpired:
                p.kill()
                p.wait()
    report['exit'] = [p.returncode for p in clients]
    for role in 'ab':
        result = tmp / (role+'-result')
        data = json.loads(result.read_text('utf8')) if result.exists() else {'failure': 'no result'}
        pcm = tmp / (role+'-pcm')
        if pcm.exists():
            samples = [x for x, in struct.iter_unpack('<f', pcm.read_bytes())]
            data['pcmBytes'] = pcm.stat().st_size
            data['pcmHz'] = round(sum(x <= 0 < y for x, y in zip(samples, samples[1:])) * 48000 / len(samples), 1)
            data['pcmRms'] = round(math.sqrt(sum(x*x for x in samples) / len(samples)), 4)
        report[role] = data
    dest = tmp/'b-received.wav'
    report['exact'] = dest.exists() and dest.read_bytes() == (tmp/'tone.wav').read_bytes()
    report['pass'] = report['exact'] and report['b'].get('rejectedBadFile', False) and report['exit'] == [0, 0] and all(
        report[r].get('ok', False) and report[r].get('pcmBytes') == 576000
        and abs(report[r].get('pcmHz', 0)-hz) < 12 and report[r]['pcmRms'] > 0.01
        for r, hz in [('a',660), ('b',440)])
    print(json.dumps(report), flush=True)
    (out/(version+'.json')).write_text(json.dumps(report, indent=2)+'\n', 'utf8')
    return report['pass']


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--mc', type=Path, default=Path('C:/.minecraft'))
    parser.add_argument('--out', type=Path, required=True)
    parser.add_argument('--version', choices=PROFILES)
    parser.add_argument('--jar', type=Path)
    args = parser.parse_args()
    if args.jar and not args.version:
        parser.error('--jar requires --version')
    args.out.mkdir(parents=True, exist_ok=True)
    passed = True
    for version in ([args.version] if args.version else PROFILES):
        print('Testing', version, flush=True)
        with tempfile.TemporaryDirectory(prefix='stage-rtc-') as td:
            passed &= run(args.mc.resolve(), version, Path(td), args.out, args.jar)
    raise SystemExit(0 if passed else 1)
